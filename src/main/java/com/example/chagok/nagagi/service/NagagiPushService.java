package com.example.chagok.nagagi.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import com.example.chagok.nagagi.repository.NagagiDomainQueryRepository;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.model.entity.PushSendLogEntity;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.repository.PushSendLogRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.PushInstallationChangeNotifier;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;

/**
 * 나가기 정산 안내 FCM 비동기 발송 서비스 (단일 공용 push_send_log 테이블 사용).
 * - 동일 recordId에 대해 1회만 정산 안내를 발송한다 (재스캔·재구독 중복 발송 방지).
 * - Android는 notification, WEB은 Service Worker 호환 data-only payload를 사용하며 type=NAGAGI_PAYMENT_REQUEST를 사용한다.
 * - FID 등 기기 비밀값은 로그나 응답에 절대 남기지 않는다.
 */
@Slf4j
@Service
public class NagagiPushService {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static final String MESSAGE_TYPE = PushSendLogEntity.TYPE_NAGAGI_PAYMENT_REQUEST;
    public static final String MESSAGE_TITLE = "주차요금 정산 안내";
    public static final String MESSAGE_BODY = "주차요금을 정산해주세요.";

    public static final String STATUS_NOT_REQUIRED = "NOT_REQUIRED";
    public static final String STATUS_NO_MEMBER = PushSendLogEntity.STATUS_NO_MEMBER;
    public static final String STATUS_NO_DEVICE = PushSendLogEntity.STATUS_NO_DEVICE;
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ACCEPTED = PushSendLogEntity.STATUS_ACCEPTED;
    public static final String STATUS_FAILED = PushSendLogEntity.STATUS_FAILED;
    public static final String STATUS_UNKNOWN = PushSendLogEntity.STATUS_UNKNOWN;

    private final NagagiDomainQueryRepository domainQueryRepository;
    private final PushInstallationRepository pushInstallationRepository;
    private final PushSendLogRepository pushSendLogRepository;
    private final FirebasePushSender firebasePushSender;
    private final ObjectProvider<PushInstallationChangeNotifier> installationChangeNotifierProvider;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final ExecutorService dispatchExecutor;

    private final Set<Long> inFlightRecordIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public NagagiPushService(
            NagagiDomainQueryRepository domainQueryRepository,
            PushInstallationRepository pushInstallationRepository,
            PushSendLogRepository pushSendLogRepository,
            FirebasePushSender firebasePushSender,
            ObjectProvider<PushInstallationChangeNotifier> installationChangeNotifierProvider,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            @Value("${app.nagagi.push-worker-threads:2}") int workerThreads) {
        this.domainQueryRepository = domainQueryRepository;
        this.pushInstallationRepository = pushInstallationRepository;
        this.pushSendLogRepository = pushSendLogRepository;
        this.firebasePushSender = firebasePushSender;
        this.installationChangeNotifierProvider = installationChangeNotifierProvider;
        this.eventPublisher = eventPublisher;
        this.clock = clock;

        AtomicInteger seq = new AtomicInteger(1);
        this.dispatchExecutor = Executors.newFixedThreadPool(Math.max(1, workerThreads), runnable -> {
            Thread t = new Thread(runnable, "nagagi-push-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 동일 recordId에 이미 정산 안내 발송 이력이 있으면 재발송하지 않고, 없을 때만 비동기로 발송한다.
     */
    public void requestPaymentPushAsync(Long recordId, Long memberId) {
        if (recordId == null || shuttingDown.get()) {
            return;
        }
        if (pushSendLogRepository.existsByRecordIdAndMessageType(recordId, MESSAGE_TYPE)) {
            return;
        }
        if (!inFlightRecordIds.add(recordId)) {
            return;
        }
        dispatchExecutor.submit(() -> {
            try {
                dispatchForRecord(recordId, memberId);
            } finally {
                inFlightRecordIds.remove(recordId);
            }
        });
    }

    public String resolvePushStatus(Long recordId) {
        if (recordId == null) {
            return STATUS_NOT_REQUIRED;
        }
        if (inFlightRecordIds.contains(recordId)) {
            return STATUS_PENDING;
        }
        List<PushSendLogEntity> logs =
                pushSendLogRepository.findAllByRecordIdAndMessageTypeOrderByLogIdAsc(recordId, MESSAGE_TYPE);
        if (logs == null || logs.isEmpty()) {
            return STATUS_NOT_REQUIRED;
        }
        boolean anyAccepted = false;
        boolean anyUnknown = false;
        boolean anyNoMember = false;
        boolean anyNoDevice = false;
        for (PushSendLogEntity row : logs) {
            switch (row.getStatus()) {
                case PushSendLogEntity.STATUS_ACCEPTED -> anyAccepted = true;
                case PushSendLogEntity.STATUS_UNKNOWN -> anyUnknown = true;
                case PushSendLogEntity.STATUS_NO_MEMBER -> anyNoMember = true;
                case PushSendLogEntity.STATUS_NO_DEVICE -> anyNoDevice = true;
                default -> { }
            }
        }
        if (anyAccepted) return STATUS_ACCEPTED;
        if (anyUnknown) return STATUS_UNKNOWN;
        if (anyNoMember) return STATUS_NO_MEMBER;
        if (anyNoDevice) return STATUS_NO_DEVICE;
        return STATUS_FAILED;
    }

    private void dispatchForRecord(Long recordId, Long memberId) {
        if (pushSendLogRepository.existsByRecordIdAndMessageType(recordId, MESSAGE_TYPE)) {
            return;
        }
        String batchId = UUID.randomUUID().toString();
        LocalDateTime now = nowSeoul();

        if (memberId == null) {
            saveLog(batchId, recordId, null, null, null, STATUS_NO_MEMBER, null, null, now);
            eventPublisher.publishEvent(new NagagiRecordStateChangedEvent(recordId, null, "PUSH_STATUS_UPDATED"));
            return;
        }

        List<PushInstallationEntity> devices = domainQueryRepository.findPushInstallationsByMemberId(memberId);
        if (devices == null || devices.isEmpty()) {
            saveLog(batchId, recordId, memberId, null, null, STATUS_NO_DEVICE, null, null, now);
            eventPublisher.publishEvent(new NagagiRecordStateChangedEvent(recordId, null, "PUSH_STATUS_UPDATED"));
            return;
        }

        for (PushInstallationEntity device : devices) {
            if (shuttingDown.get()) {
                break;
            }
            String status;
            String errorCode = null;
            String errorMessage = null;
            UUID logInstallationId = device.getInstallationId();
            try {
                Message message = buildPaymentRequestMessage(device);
                FirebasePushSender.SendResult result = firebasePushSender.send(message);
                switch (result) {
                    case ACCEPTED -> status = STATUS_ACCEPTED;
                    case UNREGISTERED -> {
                        status = STATUS_FAILED;
                        errorCode = "FCM_UNREGISTERED";
                        errorMessage = "Firebase에 등록되지 않은 기기입니다.";
                        cleanupUnregisteredInstallation(device);
                        logInstallationId = null;
                    }
                    case TEMPORARY_FAILURE -> {
                        status = STATUS_FAILED;
                        errorCode = "FCM_TEMPORARY_FAILURE";
                        errorMessage = "일시적인 푸시 발송 오류가 발생했습니다.";
                    }
                    case DISABLED -> {
                        status = STATUS_FAILED;
                        errorCode = "FIREBASE_DISABLED";
                        errorMessage = "Firebase 발송이 비활성화되어 있습니다.";
                    }
                    case FAILED -> {
                        status = STATUS_FAILED;
                        errorCode = "FCM_REJECTED";
                        errorMessage = "Firebase가 푸시 발송을 거부했습니다.";
                    }
                    default -> {
                        status = STATUS_UNKNOWN;
                        errorCode = "DELIVERY_UNKNOWN";
                        errorMessage = "외부 푸시 발송 결과를 확인할 수 없습니다.";
                    }
                }
            } catch (Throwable unexpected) {
                log.warn("FCM 호출 후 결과 불명확 recordId={} installationId={}", recordId, device.getInstallationId());
                status = STATUS_UNKNOWN;
                errorCode = "DELIVERY_UNKNOWN";
                errorMessage = "외부 푸시 발송 결과를 확인할 수 없습니다.";
            }

            saveLog(batchId, recordId, memberId, logInstallationId, device.getPlatform().name(),
                    status, errorCode, errorMessage, nowSeoul());
        }

        eventPublisher.publishEvent(new NagagiRecordStateChangedEvent(recordId, null, "PUSH_STATUS_UPDATED"));
    }

    private void saveLog(
            String batchId,
            Long recordId,
            Long memberId,
            UUID installationId,
            String platform,
            String status,
            String errorCode,
            String errorMessage,
            LocalDateTime sentAt) {
        try {
            pushSendLogRepository.saveAndFlush(PushSendLogEntity.builder()
                    .batchId(batchId)
                    .messageType(MESSAGE_TYPE)
                    .memberId(memberId)
                    .installationId(installationId)
                    .platform(platform)
                    .recordId(recordId)
                    .title(MESSAGE_TITLE)
                    .body(MESSAGE_BODY)
                    .status(status)
                    .errorCode(errorCode)
                    .errorMessage(errorMessage)
                    .sentAt(sentAt)
                    .build());
        } catch (RuntimeException e) {
            log.warn("push_send_log 저장 실패 recordId={}: {}", recordId, e.getMessage());
        }
    }

    static Message buildPaymentRequestMessage(PushInstallationEntity installation) {
        Message.Builder builder = Message.builder()
                .setFid(installation.getFid())
                .putData("type", MESSAGE_TYPE);
        if (installation.getPlatform() == Platform.WEB) {
            builder.putData("title", MESSAGE_TITLE)
                    .putData("body", MESSAGE_BODY);
        } else {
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

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        dispatchExecutor.shutdownNow();
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(SEOUL).toLocalDateTime();
    }
}
