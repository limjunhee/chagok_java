package com.example.chagok.nagagi.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.nagagi.entity.NagagiPushDeliveryEntity;
import com.example.chagok.nagagi.entity.NagagiPushRequestEntity;
import com.example.chagok.nagagi.repository.NagagiPushDeliveryRepository;
import com.example.chagok.nagagi.repository.NagagiPushRequestRepository;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.PushInstallationChangeNotifier;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;

/**
 * 나가기 정산 요청 FCM 비동기 발송 서비스.
 * - 요금 스냅샷/요청 저장 트랜잭션 커밋 이후 독립 스레드풀에서 실행해 OCR 수신 루프를 막지 않는다.
 * - 기존 FirebasePushSender 및 Android(notification) / WEB(data-only) 형식을 재사용한다.
 * - 메시지 type은 NAGAGI_PAYMENT_REQUEST를 사용하며 TEST로 위장하지 않는다.
 * - 기기별 행 잠금 선점(PENDING -> DISPATCHING)으로 중복 발송을 방지하고,
 *   외부 호출 결과가 불명확하면 UNKNOWN으로 남겨 무조건 재발송하지 않는다.
 * - FID/인증 키 등 민감한 기기 비밀값은 로그나 응답에 절대 남기지 않는다.
 */
@Slf4j
@Service
public class NagagiPushService {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static final String MESSAGE_TYPE = "NAGAGI_PAYMENT_REQUEST";
    public static final String MESSAGE_TITLE = "주차요금 정산 안내";
    public static final String MESSAGE_BODY = "주차요금을 정산해주세요.";

    private final NagagiPushRequestRepository pushRequestRepository;
    private final NagagiPushDeliveryRepository pushDeliveryRepository;
    private final MemberRepository memberRepository;
    private final PushInstallationRepository pushInstallationRepository;
    private final FirebasePushSender firebasePushSender;
    private final ObjectProvider<PushInstallationChangeNotifier> installationChangeNotifierProvider;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final ExecutorService dispatchExecutor;

    private final Set<Long> activeRequestIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public NagagiPushService(
            NagagiPushRequestRepository pushRequestRepository,
            NagagiPushDeliveryRepository pushDeliveryRepository,
            MemberRepository memberRepository,
            PushInstallationRepository pushInstallationRepository,
            FirebasePushSender firebasePushSender,
            ObjectProvider<PushInstallationChangeNotifier> installationChangeNotifierProvider,
            ApplicationEventPublisher eventPublisher,
            TransactionTemplate transactionTemplate,
            Clock clock,
            @Value("${app.nagagi.push-worker-threads:2}") int workerThreads) {
        this.pushRequestRepository = pushRequestRepository;
        this.pushDeliveryRepository = pushDeliveryRepository;
        this.memberRepository = memberRepository;
        this.pushInstallationRepository = pushInstallationRepository;
        this.firebasePushSender = firebasePushSender;
        this.installationChangeNotifierProvider = installationChangeNotifierProvider;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;

        AtomicInteger seq = new AtomicInteger(1);
        this.dispatchExecutor = Executors.newFixedThreadPool(Math.max(1, workerThreads), runnable -> {
            Thread t = new Thread(runnable, "nagagi-push-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 서버 재시작 시 미완료 정산 요청 복구:
     * - DISPATCHING(외부 호출 여부 불명확) -> UNKNOWN 확정, 재발송 금지
     * - 미발송 PENDING만 재개
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverPendingPushRequestsOnStartup() {
        if (shuttingDown.get()) {
            return;
        }
        List<NagagiPushRequestEntity> pending = pushRequestRepository
                .findByStatusIn(List.of(NagagiPushRequestEntity.STATUS_PENDING));
        if (pending == null || pending.isEmpty()) {
            return;
        }
        for (NagagiPushRequestEntity req : pending) {
            if (shuttingDown.get()) {
                break;
            }
            Long pushRequestId = req.getPushRequestId();
            Boolean hasPendingDeliveries = transactionTemplate.execute(tx -> {
                LocalDateTime now = nowSeoul();
                pushDeliveryRepository.markDispatchingAsUnknown(pushRequestId, now);
                List<NagagiPushDeliveryEntity> deliveries =
                        pushDeliveryRepository.findAllByPushRequestIdOrderByDeliveryIdAsc(pushRequestId);
                boolean anyPending = deliveries.stream()
                        .anyMatch(d -> NagagiPushDeliveryEntity.STATUS_PENDING.equals(d.getStatus()));
                if (!anyPending) {
                    finalizeRequestStatusInTx(pushRequestId, now);
                    return Boolean.FALSE;
                }
                return Boolean.TRUE;
            });
            if (Boolean.TRUE.equals(hasPendingDeliveries)) {
                enqueue(pushRequestId);
            }
        }
    }

    public void enqueue(Long pushRequestId) {
        if (pushRequestId == null || shuttingDown.get()) {
            return;
        }
        dispatchExecutor.submit(() -> processPushRequest(pushRequestId));
    }

    public void processPushRequest(Long pushRequestId) {
        if (pushRequestId == null || !activeRequestIds.add(pushRequestId)) {
            return;
        }
        try {
            List<Long> pendingDeliveryIds = transactionTemplate.execute(tx ->
                    pushDeliveryRepository.findAllByPushRequestIdOrderByDeliveryIdAsc(pushRequestId).stream()
                            .filter(d -> NagagiPushDeliveryEntity.STATUS_PENDING.equals(d.getStatus()))
                            .map(NagagiPushDeliveryEntity::getDeliveryId)
                            .toList());

            if (pendingDeliveryIds != null) {
                for (Long deliveryId : pendingDeliveryIds) {
                    if (shuttingDown.get()) {
                        break;
                    }
                    dispatchSingleDelivery(deliveryId);
                }
            }

            if (shuttingDown.get()) {
                transactionTemplate.executeWithoutResult(tx ->
                        pushDeliveryRepository.markDispatchingAsUnknown(pushRequestId, nowSeoul()));
                return;
            }

            Long recordId = transactionTemplate.execute(tx -> finalizeRequestStatusInTx(pushRequestId, nowSeoul()));
            if (recordId != null) {
                eventPublisher.publishEvent(new NagagiRecordStateChangedEvent(recordId, null, "PUSH_STATUS_UPDATED"));
            }
        } catch (Throwable unexpected) {
            log.warn("나가기 정산 안내 FCM 처리 중 예기치 못한 오류 pushRequestId={}", pushRequestId);
            try {
                Long recordId = transactionTemplate.execute(tx -> {
                    LocalDateTime now = nowSeoul();
                    pushDeliveryRepository.markDispatchingAsUnknown(pushRequestId, now);
                    return finalizeRequestStatusInTx(pushRequestId, now);
                });
                if (recordId != null) {
                    eventPublisher.publishEvent(new NagagiRecordStateChangedEvent(recordId, null, "PUSH_STATUS_UPDATED"));
                }
            } catch (RuntimeException ignored) {
            }
        } finally {
            activeRequestIds.remove(pushRequestId);
        }
    }

    private void dispatchSingleDelivery(Long deliveryId) {
        if (shuttingDown.get()) {
            return;
        }

        // 1단계: 짧은 트랜잭션으로 행 잠금 선점 (PENDING -> DISPATCHING)
        PushInstallationEntity targetInstallation = transactionTemplate.execute(tx -> {
            NagagiPushDeliveryEntity delivery = pushDeliveryRepository.findByIdForUpdate(deliveryId)
                    .or(() -> pushDeliveryRepository.findById(deliveryId))
                    .orElse(null);
            if (delivery == null || !NagagiPushDeliveryEntity.STATUS_PENDING.equals(delivery.getStatus())) {
                return null;
            }

            LocalDateTime now = nowSeoul();
            MemberEntity member = memberRepository.findById(delivery.getMemberId()).orElse(null);
            if (member == null || member.getStatus() == MemberStatus.WITHDRAWN) {
                delivery.setStatus(NagagiPushDeliveryEntity.STATUS_FAILED);
                delivery.setErrorCode("MEMBER_WITHDRAWN");
                delivery.setErrorMessage("탈퇴하거나 존재하지 않는 회원입니다.");
                delivery.setUpdatedAt(now);
                pushDeliveryRepository.saveAndFlush(delivery);
                return null;
            }

            PushInstallationEntity installation = pushInstallationRepository
                    .findById(delivery.getInstallationId())
                    .orElse(null);
            if (installation == null || !installation.getMemberId().equals(delivery.getMemberId())) {
                delivery.setStatus(NagagiPushDeliveryEntity.STATUS_FAILED);
                delivery.setErrorCode("DEVICE_UNAVAILABLE");
                delivery.setErrorMessage("유효하지 않거나 소유자가 변경된 기기입니다.");
                delivery.setUpdatedAt(now);
                pushDeliveryRepository.saveAndFlush(delivery);
                return null;
            }

            delivery.setStatus(NagagiPushDeliveryEntity.STATUS_DISPATCHING);
            delivery.setUpdatedAt(now);
            pushDeliveryRepository.saveAndFlush(delivery);
            return installation;
        });

        if (targetInstallation == null) {
            return;
        }

        // 2단계: 트랜잭션 밖에서 외부 FCM 발송 (Android=notification, WEB=data-only)
        String finalStatus;
        String errorCode = null;
        String errorMessage = null;
        try {
            Message message = buildPaymentRequestMessage(targetInstallation);
            FirebasePushSender.SendResult result = firebasePushSender.send(message);
            switch (result) {
                case ACCEPTED -> finalStatus = NagagiPushDeliveryEntity.STATUS_ACCEPTED;
                case UNREGISTERED -> {
                    finalStatus = NagagiPushDeliveryEntity.STATUS_FAILED;
                    errorCode = "FCM_UNREGISTERED";
                    errorMessage = "Firebase에 등록되지 않은 기기입니다.";
                    cleanupUnregisteredInstallation(targetInstallation);
                }
                case TEMPORARY_FAILURE -> {
                    finalStatus = NagagiPushDeliveryEntity.STATUS_FAILED;
                    errorCode = "FCM_TEMPORARY_FAILURE";
                    errorMessage = "일시적인 푸시 발송 오류가 발생했습니다.";
                }
                case DISABLED -> {
                    finalStatus = NagagiPushDeliveryEntity.STATUS_FAILED;
                    errorCode = "FIREBASE_DISABLED";
                    errorMessage = "Firebase 발송이 비활성화되어 있습니다.";
                }
                case FAILED -> {
                    finalStatus = NagagiPushDeliveryEntity.STATUS_FAILED;
                    errorCode = "FCM_REJECTED";
                    errorMessage = "Firebase가 푸시 발송을 거부했습니다.";
                }
                default -> {
                    finalStatus = NagagiPushDeliveryEntity.STATUS_UNKNOWN;
                    errorCode = "DELIVERY_UNKNOWN";
                    errorMessage = "외부 푸시 발송 결과를 확인할 수 없습니다.";
                }
            }
        } catch (Throwable unexpected) {
            // FID 등 민감 정보는 절대 로깅하지 않는다.
            log.warn("FCM 호출 후 결과 불명확 deliveryId={} installationId={}",
                    deliveryId, targetInstallation.getInstallationId());
            finalStatus = NagagiPushDeliveryEntity.STATUS_UNKNOWN;
            errorCode = "DELIVERY_UNKNOWN";
            errorMessage = "외부 푸시 발송 결과를 확인할 수 없습니다.";
        }

        // 3단계: 짧은 트랜잭션으로 기기 결과 반영
        String statusToSave = finalStatus;
        String codeToSave = errorCode;
        String msgToSave = errorMessage;
        transactionTemplate.executeWithoutResult(tx -> {
            NagagiPushDeliveryEntity delivery = pushDeliveryRepository.findById(deliveryId).orElse(null);
            if (delivery == null) {
                return;
            }
            delivery.setStatus(statusToSave);
            delivery.setErrorCode(codeToSave);
            delivery.setErrorMessage(msgToSave);
            delivery.setUpdatedAt(nowSeoul());
            pushDeliveryRepository.saveAndFlush(delivery);
        });
    }

    static Message buildPaymentRequestMessage(PushInstallationEntity installation) {
        Message.Builder builder = Message.builder()
                .setFid(installation.getFid())
                .putData("type", MESSAGE_TYPE);
        if (installation.getPlatform() == Platform.WEB) {
            // WEB은 기존 Service Worker 호환 data-only payload 사용 (중복 알림 방지, 결제 딥링크/자동결제 없음)
            builder.putData("title", MESSAGE_TITLE)
                    .putData("body", MESSAGE_BODY);
        } else {
            // Android는 기존 notification 방식 유지
            builder.setNotification(Notification.builder()
                    .setTitle(MESSAGE_TITLE)
                    .setBody(MESSAGE_BODY)
                    .build());
        }
        return builder.build();
    }

    private void cleanupUnregisteredInstallation(PushInstallationEntity installation) {
        try {
            log.warn("나가기 정산 안내 FCM UNREGISTERED 기기 정리 installationId={} memberId={}",
                    installation.getInstallationId(), installation.getMemberId());
            pushInstallationRepository.deleteOwnedWithFid(
                    installation.getInstallationId(),
                    installation.getMemberId(),
                    installation.getFid());
            PushInstallationChangeNotifier notifier = installationChangeNotifierProvider.getIfAvailable();
            if (notifier != null) {
                notifier.changed();
            }
        } catch (RuntimeException ignored) {
        }
    }

    private Long finalizeRequestStatusInTx(Long pushRequestId, LocalDateTime now) {
        NagagiPushRequestEntity request = pushRequestRepository.findById(pushRequestId).orElse(null);
        if (request == null) {
            return null;
        }
        List<NagagiPushDeliveryEntity> deliveries =
                pushDeliveryRepository.findAllByPushRequestIdOrderByDeliveryIdAsc(pushRequestId);

        int accepted = 0;
        int failed = 0;
        int unknown = 0;
        int pending = 0;
        for (NagagiPushDeliveryEntity d : deliveries) {
            switch (d.getStatus()) {
                case NagagiPushDeliveryEntity.STATUS_ACCEPTED -> accepted++;
                case NagagiPushDeliveryEntity.STATUS_FAILED -> failed++;
                case NagagiPushDeliveryEntity.STATUS_UNKNOWN -> unknown++;
                case NagagiPushDeliveryEntity.STATUS_PENDING, NagagiPushDeliveryEntity.STATUS_DISPATCHING -> pending++;
                default -> unknown++;
            }
        }

        request.setAcceptedDevices(accepted);
        request.setFailedDevices(failed);
        request.setUnknownDevices(unknown);
        request.setUpdatedAt(now);

        if (accepted > 0) {
            request.setStatus(NagagiPushRequestEntity.STATUS_ACCEPTED);
            if (pending == 0) {
                request.setCompletedAt(now);
            }
        } else if (pending > 0) {
            request.setStatus(NagagiPushRequestEntity.STATUS_PENDING);
        } else if (unknown > 0) {
            request.setStatus(NagagiPushRequestEntity.STATUS_UNKNOWN);
            request.setCompletedAt(now);
        } else {
            request.setStatus(NagagiPushRequestEntity.STATUS_FAILED);
            request.setCompletedAt(now);
        }

        pushRequestRepository.saveAndFlush(request);
        return request.getRecordId();
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        for (Long reqId : activeRequestIds) {
            try {
                transactionTemplate.executeWithoutResult(tx ->
                        pushDeliveryRepository.markDispatchingAsUnknown(reqId, nowSeoul()));
            } catch (RuntimeException ignored) {
            }
        }
        dispatchExecutor.shutdownNow();
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(SEOUL).toLocalDateTime();
    }
}
