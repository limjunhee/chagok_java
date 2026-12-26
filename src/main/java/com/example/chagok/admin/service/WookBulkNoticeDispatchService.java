package com.example.chagok.admin.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.entity.WookNoticeDeliveryEntity;
import com.example.chagok.admin.model.entity.WookNoticeSendJobEntity;
import com.example.chagok.admin.repository.WookBulkNoticeRepository;
import com.example.chagok.admin.repository.WookNoticeDeliveryRepository;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.MemberPushInstallationService;

@Slf4j
@Service
public class WookBulkNoticeDispatchService {

    private final WookBulkNoticeRepository noticeRepository;
    private final WookNoticeDeliveryRepository deliveryRepository;
    private final MemberRepository memberRepository;
    private final PushInstallationRepository pushInstallationRepository;
    private final MemberPushInstallationService memberPushInstallationService;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final int batchSize;
    private final ExecutorService jobExecutor;
    private final ExecutorService deliveryExecutor;

    private final Set<String> activeSendIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookBulkNoticeDispatchService(
            WookBulkNoticeRepository noticeRepository,
            WookNoticeDeliveryRepository deliveryRepository,
            MemberRepository memberRepository,
            PushInstallationRepository pushInstallationRepository,
            MemberPushInstallationService memberPushInstallationService,
            TransactionTemplate transactionTemplate,
            Clock clock,
            @Value("${app.wook-notices.worker-threads:4}") int workerThreads,
            @Value("${app.wook-notices.batch-size:50}") int batchSize) {
        this.noticeRepository = noticeRepository;
        this.deliveryRepository = deliveryRepository;
        this.memberRepository = memberRepository;
        this.pushInstallationRepository = pushInstallationRepository;
        this.memberPushInstallationService = memberPushInstallationService;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.batchSize = Math.max(1, batchSize);
        int workers = Math.max(1, workerThreads);
        AtomicInteger jobSeq = new AtomicInteger(1);
        AtomicInteger workerSeq = new AtomicInteger(1);
        this.jobExecutor = Executors.newFixedThreadPool(Math.max(1, Math.min(2, workers)), r -> {
            Thread t = new Thread(r, "wook-notice-job-" + jobSeq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.deliveryExecutor = Executors.newFixedThreadPool(workers, r -> {
            Thread t = new Thread(r, "wook-notice-worker-" + workerSeq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 서버 재시작 후 QUEUED/PROCESSING 상태로 멈춘 다중 공지 작업을 복구한다.
     * - DISPATCHING: 이전 프로세스에서 외부 FCM 호출 여부가 불명확하므로 절대 재발송하지 않고 UNKNOWN으로 확정
     * - PENDING: 아직 발송 시작 전이므로 중복 발송 없이 발송 재개
     * - 남은 PENDING이 없으면 집계 갱신 후 COMPLETED 확정
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverIncompleteJobsOnStartup() {
        try {
            recoverIncompleteJobs();
        } catch (RuntimeException e) { // 정리 작업이 실패해도 서버는 켜져야 한다
            log.warn("중단된 공지 발송 작업 복구 실패", e);
        }
    }

    public void recoverIncompleteJobs() {
        if (shuttingDown.get()) {
            return;
        }
        List<WookNoticeSendJobEntity> incompleteJobs =
                noticeRepository.findByStateInOrderByCreatedAtAsc(List.of("QUEUED", "PROCESSING"));
        if (incompleteJobs == null || incompleteJobs.isEmpty()) {
            return;
        }
        for (WookNoticeSendJobEntity candidate : incompleteJobs) {
            if (shuttingDown.get()) {
                break;
            }
            String sendId = candidate.getSendId();
            Boolean hasPendingToResume = transactionTemplate.execute(status -> {
                WookNoticeSendJobEntity job = noticeRepository.findById(sendId).orElse(null);
                if (job == null || "COMPLETED".equals(job.getState())) {
                    return Boolean.FALSE;
                }
                LocalDateTime now = nowSeoul();
                // 발송 도중 중단되어 성공 여부를 알 수 없는 DISPATCHING은 재발송 금지 -> UNKNOWN 확정
                deliveryRepository.markDispatchingAsUnknown(sendId, now);
                // clearAutomatically=true 이후 관리 상태 job을 다시 조회한다.
                job = noticeRepository.findById(sendId).orElse(null);
                if (job == null || "COMPLETED".equals(job.getState())) {
                    return Boolean.FALSE;
                }

                List<WookNoticeDeliveryEntity> deliveries =
                        deliveryRepository.findAllBySendIdOrderByDeliveryIdAsc(sendId);
                int accepted = 0;
                int failed = 0;
                int skipped = 0;
                int unknown = 0;
                int pending = 0;
                for (WookNoticeDeliveryEntity d : deliveries) {
                    switch (d.getStatus()) {
                        case "ACCEPTED" -> accepted++;
                        case "FAILED" -> failed++;
                        case "SKIPPED" -> skipped++;
                        case "UNKNOWN" -> unknown++;
                        case "PENDING" -> pending++;
                        case "DISPATCHING" -> {
                            d.setStatus("UNKNOWN");
                            d.setErrorCode("DISPATCH_INTERRUPTED");
                            d.setErrorMessage("발송 처리 중 중단되어 결과를 확인할 수 없습니다.");
                            d.setUpdatedAt(now);
                            deliveryRepository.save(d);
                            unknown++;
                        }
                        default -> unknown++;
                    }
                }
                job.setAcceptedDeviceCount(accepted);
                job.setFailedDeviceCount(failed);
                job.setSkippedDeviceCount(skipped);
                job.setUnknownDeviceCount(unknown);
                job.setUpdatedAt(now);
                if (pending == 0) {
                    job.setState("COMPLETED");
                    job.setCompletedAt(now);
                    noticeRepository.saveAndFlush(job);
                    return Boolean.FALSE;
                }
                job.setState("QUEUED");
                noticeRepository.saveAndFlush(job);
                return Boolean.TRUE;
            });

            if (Boolean.TRUE.equals(hasPendingToResume)) {
                log.info("Resuming incomplete bulk notice job after restart sendId={}", sendId);
                enqueue(sendId);
            }
        }
    }

    public void enqueue(String sendId) {
        if (shuttingDown.get() || sendId == null) {
            return;
        }
        jobExecutor.submit(() -> processSendJob(sendId));
    }

    public void processSendJob(String sendId) {
        if (!activeSendIds.add(sendId)) {
            return;
        }
        try {
            JobHeader header = markProcessingAndLoadPending(sendId);
            if (header == null) {
                return;
            }

            List<Long> pendingIds = header.pendingDeliveryIds();
            for (int start = 0; start < pendingIds.size() && !shuttingDown.get(); start += batchSize) {
                int end = Math.min(pendingIds.size(), start + batchSize);
                List<Long> chunk = pendingIds.subList(start, end);
                List<CompletableFuture<Void>> futures = new ArrayList<>(chunk.size());
                for (Long deliveryId : chunk) {
                    futures.add(CompletableFuture.runAsync(
                            () -> dispatchSingleDelivery(deliveryId, header.title(), header.body()),
                            deliveryExecutor));
                }
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
                refreshJobCounters(sendId, false);
            }

            if (shuttingDown.get()) {
                // 서버 종료로 중단된 경우: DISPATCHING만 UNKNOWN으로 전환하고, 미발송 PENDING은 다음 기동에서 재개할 수 있게 보존한다.
                markInFlightAsUnknown(sendId);
                refreshJobCounters(sendId, false);
                return;
            }
            refreshJobCounters(sendId, true);
        } catch (Exception e) {
            log.error("Bulk notice job failed unexpectedly sendId={}", sendId, e);
            markInFlightAsUnknown(sendId);
            refreshJobCounters(sendId, true);
        } finally {
            activeSendIds.remove(sendId);
        }
    }

    private JobHeader markProcessingAndLoadPending(String sendId) {
        return transactionTemplate.execute(status -> {
            WookNoticeSendJobEntity job = noticeRepository.findById(sendId).orElse(null);
            if (job == null || "COMPLETED".equals(job.getState())) {
                return null;
            }
            LocalDateTime now = nowSeoul();
            job.setState("PROCESSING");
            job.setUpdatedAt(now);
            noticeRepository.saveAndFlush(job);

            List<Long> pendingIds = deliveryRepository.findAllBySendIdOrderByDeliveryIdAsc(sendId).stream()
                    .filter(d -> "PENDING".equals(d.getStatus()))
                    .map(WookNoticeDeliveryEntity::getDeliveryId)
                    .toList();
            return new JobHeader(job.getTitle(), job.getBody(), pendingIds);
        });
    }

    private void dispatchSingleDelivery(Long deliveryId, String title, String body) {
        if (shuttingDown.get()) {
            return;
        }

        // 1단계: 짧은 트랜잭션에서 행 잠금으로 PENDING을 원자적으로 선점(DISPATCHING)해 중복 발송을 방지한다.
        PushInstallationEntity liveTarget = transactionTemplate.execute(status -> {
            WookNoticeDeliveryEntity delivery = deliveryRepository.findByIdForUpdate(deliveryId)
                    .or(() -> deliveryRepository.findById(deliveryId))
                    .orElse(null);
            if (delivery == null || !"PENDING".equals(delivery.getStatus())) {
                return null;
            }
            LocalDateTime now = nowSeoul();

            MemberEntity member = memberRepository.findById(delivery.getMemberId()).orElse(null);
            if (member == null || member.getStatus() == MemberStatus.WITHDRAWN) {
                delivery.setStatus("SKIPPED");
                delivery.setErrorCode("MEMBER_WITHDRAWN");
                delivery.setErrorMessage("탈퇴하거나 존재하지 않는 회원입니다.");
                delivery.setUpdatedAt(now);
                deliveryRepository.saveAndFlush(delivery);
                return null;
            }

            PushInstallationEntity installation = pushInstallationRepository
                    .findById(delivery.getInstallationId())
                    .orElse(null);
            if (installation == null) {
                delivery.setStatus("SKIPPED");
                delivery.setErrorCode("DEVICE_DELETED");
                delivery.setErrorMessage("삭제된 기기입니다.");
                delivery.setUpdatedAt(now);
                deliveryRepository.saveAndFlush(delivery);
                return null;
            }
            if (!installation.getMemberId().equals(delivery.getMemberId())) {
                delivery.setStatus("SKIPPED");
                delivery.setErrorCode("DEVICE_OWNER_CHANGED");
                delivery.setErrorMessage("기기 소유자가 변경되어 발송을 건너뛰었습니다.");
                delivery.setUpdatedAt(now);
                deliveryRepository.saveAndFlush(delivery);
                return null;
            }

            delivery.setStatus("DISPATCHING");
            delivery.setUpdatedAt(now);
            deliveryRepository.saveAndFlush(delivery);
            return installation;
        });

        if (liveTarget == null) {
            return;
        }

        // 2단계: DB 트랜잭션 밖에서 외부 FCM 호출 (기존 플랫폼 규칙과 UNREGISTERED 정리 재사용)
        String finalStatus;
        String errorCode = null;
        String errorMessage = null;
        try {
            FirebasePushSender.SendResult result =
                    memberPushInstallationService.dispatchRawMessage(liveTarget, title, body);
            switch (result) {
                case ACCEPTED -> finalStatus = "ACCEPTED";
                case UNREGISTERED -> {
                    finalStatus = "FAILED";
                    errorCode = "FCM_UNREGISTERED";
                    errorMessage = "Firebase에 등록되지 않은 기기입니다.";
                }
                case TEMPORARY_FAILURE -> {
                    finalStatus = "FAILED";
                    errorCode = "FCM_TEMPORARY_FAILURE";
                    errorMessage = "일시적인 푸시 발송 오류가 발생했습니다.";
                }
                case DISABLED -> {
                    finalStatus = "FAILED";
                    errorCode = "FIREBASE_DISABLED";
                    errorMessage = "Firebase 발송이 비활성화되어 있습니다.";
                }
                case FAILED -> {
                    finalStatus = "FAILED";
                    errorCode = "FCM_REJECTED";
                    errorMessage = "Firebase가 푸시 발송을 거부했습니다.";
                }
                default -> {
                    finalStatus = "UNKNOWN";
                    errorCode = "DELIVERY_UNKNOWN";
                    errorMessage = "발송 결과를 확인할 수 없습니다.";
                }
            }
        } catch (Throwable unexpected) {
            log.warn("Unexpected error after invoking FCM deliveryId={} installationId={}",
                    deliveryId, liveTarget.getInstallationId());
            finalStatus = "UNKNOWN";
            errorCode = "DELIVERY_UNKNOWN";
            errorMessage = "발송 결과를 확인할 수 없습니다.";
        }

        // 3단계: 짧은 트랜잭션으로 기기 결과 저장
        String statusToSave = finalStatus;
        String codeToSave = errorCode;
        String msgToSave = errorMessage;
        transactionTemplate.executeWithoutResult(status -> {
            WookNoticeDeliveryEntity delivery = deliveryRepository.findById(deliveryId).orElse(null);
            if (delivery == null) {
                return;
            }
            delivery.setStatus(statusToSave);
            delivery.setErrorCode(codeToSave);
            delivery.setErrorMessage(msgToSave);
            delivery.setUpdatedAt(nowSeoul());
            deliveryRepository.saveAndFlush(delivery);
        });
    }

    private void markInFlightAsUnknown(String sendId) {
        try {
            transactionTemplate.executeWithoutResult(status ->
                    deliveryRepository.markDispatchingAsUnknown(sendId, nowSeoul()));
        } catch (RuntimeException ignored) {
        }
    }

    private void refreshJobCounters(String sendId, boolean markCompleted) {
        transactionTemplate.executeWithoutResult(status -> {
            WookNoticeSendJobEntity job = noticeRepository.findById(sendId).orElse(null);
            if (job == null) {
                return;
            }
            List<WookNoticeDeliveryEntity> deliveries =
                    deliveryRepository.findAllBySendIdOrderByDeliveryIdAsc(sendId);
            int accepted = 0;
            int failed = 0;
            int skipped = 0;
            int unknown = 0;
            LocalDateTime now = nowSeoul();

            for (WookNoticeDeliveryEntity d : deliveries) {
                switch (d.getStatus()) {
                    case "ACCEPTED" -> accepted++;
                    case "FAILED" -> failed++;
                    case "SKIPPED" -> skipped++;
                    case "UNKNOWN" -> unknown++;
                    case "DISPATCHING" -> {
                        if (markCompleted) {
                            d.setStatus("UNKNOWN");
                            d.setErrorCode("DISPATCH_INTERRUPTED");
                            d.setErrorMessage("발송 처리 중 중단되어 결과를 확인할 수 없습니다.");
                            d.setUpdatedAt(now);
                            deliveryRepository.save(d);
                            unknown++;
                        }
                    }
                    case "PENDING" -> {
                        if (markCompleted) {
                            d.setStatus("UNKNOWN");
                            d.setErrorCode("DISPATCH_INTERRUPTED");
                            d.setErrorMessage("서버 종료 등으로 발송 결과를 확인할 수 없습니다.");
                            d.setUpdatedAt(now);
                            deliveryRepository.save(d);
                            unknown++;
                        }
                    }
                    default -> unknown++;
                }
            }

            job.setAcceptedDeviceCount(accepted);
            job.setFailedDeviceCount(failed);
            job.setSkippedDeviceCount(skipped);
            job.setUnknownDeviceCount(unknown);
            job.setUpdatedAt(now);
            if (markCompleted) {
                job.setState("COMPLETED");
                job.setCompletedAt(now);
            }
            noticeRepository.saveAndFlush(job);
        });
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        for (String sendId : activeSendIds) {
            markInFlightAsUnknown(sendId);
        }
        deliveryExecutor.shutdownNow();
        jobExecutor.shutdownNow();
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDateTime();
    }

    private record JobHeader(String title, String body, List<Long> pendingDeliveryIds) {
    }
}
