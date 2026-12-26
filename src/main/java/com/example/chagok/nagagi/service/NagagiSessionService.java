package com.example.chagok.nagagi.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.nagagi.NagagiException;
import com.example.chagok.nagagi.dto.NagagiDtos.AdminExitRequest;
import com.example.chagok.nagagi.dto.NagagiDtos.CompletedEventData;
import com.example.chagok.nagagi.dto.NagagiDtos.DetectionItem;
import com.example.chagok.nagagi.dto.NagagiDtos.ErrorEventData;
import com.example.chagok.nagagi.dto.NagagiDtos.ProgressEventData;
import com.example.chagok.nagagi.dto.NagagiDtos.SessionAcceptedResponse;
import com.example.chagok.nagagi.dto.NagagiDtos.SessionCancelResponse;
import com.example.chagok.nagagi.dto.NagagiDtos.SessionDetailResponse;
import com.example.chagok.nagagi.dto.NagagiDtos.StartedEventData;
import com.example.chagok.nagagi.dto.NagagiDtos.StreamEventEnvelope;
import com.example.chagok.nagagi.service.NagagiMediaStorageService.StoredMediaFile;
import com.example.chagok.nagagi.service.NagagiPersistenceService.AuthorizedAdminBranch;
import com.example.chagok.nagagi.service.NagagiPersistenceService.ConfirmedDetectionCommand;
import com.example.chagok.nagagi.service.NagagiPersistenceService.ConfirmedMatchResult;
import com.example.chagok.nagagi.service.NagagiPersistenceService.DetectionRecord;
import com.example.chagok.nagagi.service.NagagiPythonClient.OutcomeStatus;
import com.example.chagok.nagagi.service.NagagiPythonClient.PythonPlateEvent;
import com.example.chagok.nagagi.service.NagagiPythonClient.StreamDecision;
import com.example.chagok.nagagi.service.NagagiPythonClient.StreamHandle;
import com.example.chagok.nagagi.service.NagagiPythonClient.StreamOutcome;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 관리자 "나가기" 세션 오케스트레이션 서비스 (인메모리 세션 + 실시간 요금 계산 + 공용 push_send_log).
 * - 별도 나가기 전용 DB 테이블 없이 서버 메모리로 페이지 이동·새로고침 복귀를 지원한다.
 * - 이벤트 구독이 끊겨도 백그라운드 OCR 분석은 계속 진행된다.
 */
@Slf4j
@Service
public class NagagiSessionService {

    public static final String BASE_PATH = "/api/admin/nagagi/v1";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELED = "CANCELED";

    private static final long SUBSCRIBER_WAIT_MS = 5_000L;

    private final NagagiPersistenceService persistenceService;
    private final NagagiPythonClient pythonClient;
    private final NagagiMediaStorageService mediaStorageService;
    private final NagagiPushService pushService;
    private final ObjectWriter eventWriter;

    private final int maxActiveSessions;
    private final int maxStoredSessions;
    private final int maxEventsPerSession;
    private final int maxSeenPythonSeqs;
    private final int maxSubscribersPerSession;
    private final long progressThrottleMs;
    private final Duration completedSessionTtl;
    private final Duration finishedSessionTtl;

    private final ExecutorService sessionExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, ActiveNagagiSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<AdminBranchKey, ActiveNagagiSession> latestByOwner = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<OwnerRequestKey, String> sessionIdByRequest = new ConcurrentHashMap<>();
    private final Object capacityLock = new Object();
    private final AtomicInteger activeSessionCount = new AtomicInteger(0);
    private final AtomicLong trackedDiskBytes = new AtomicLong(0L);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public NagagiSessionService(
            NagagiPersistenceService persistenceService,
            NagagiPythonClient pythonClient,
            NagagiMediaStorageService mediaStorageService,
            NagagiPushService pushService,
            JsonMapper jsonMapper,
            @Value("${app.nagagi.max-active-sessions:4}") int maxActiveSessions,
            @Value("${app.nagagi.max-in-memory-sessions:50}") int maxStoredSessions,
            @Value("${app.nagagi.max-events-per-session:10000}") int maxEventsPerSession,
            @Value("${app.nagagi.max-seen-python-seqs:40000}") int maxSeenPythonSeqs,
            @Value("${app.nagagi.max-subscribers-per-session:8}") int maxSubscribersPerSession,
            @Value("${app.nagagi.progress-throttle-ms:250}") long progressThrottleMs,
            @Value("${app.nagagi.media-retention:PT2H}") String completedSessionTtl,
            @Value("${app.nagagi.in-memory-session-ttl:PT30M}") String finishedSessionTtl,
            @Value("${app.nagagi.cleanup-interval:PT1M}") String cleanupInterval) {
        this.persistenceService = persistenceService;
        this.pythonClient = pythonClient;
        this.mediaStorageService = mediaStorageService;
        this.pushService = pushService;
        this.eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        this.maxStoredSessions = Math.max(this.maxActiveSessions, maxStoredSessions);
        this.maxEventsPerSession = Math.max(16, maxEventsPerSession);
        this.maxSeenPythonSeqs = Math.max(this.maxEventsPerSession, maxSeenPythonSeqs);
        this.maxSubscribersPerSession = Math.max(1, maxSubscribersPerSession);
        this.progressThrottleMs = Math.max(0L, progressThrottleMs);
        this.completedSessionTtl = Duration.parse(completedSessionTtl);
        this.finishedSessionTtl = Duration.parse(finishedSessionTtl);

        this.sessionExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions, daemonThreadFactory("nagagi-session-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("nagagi-cleanup-"));

        long cleanupPeriodMs = Math.max(1_000L, Duration.parse(cleanupInterval).toMillis());
        this.cleanupExecutor.scheduleWithFixedDelay(
                this::cleanupExpiredSessionsSafe,
                cleanupPeriodMs,
                cleanupPeriodMs,
                TimeUnit.MILLISECONDS);
    }

    @EventListener
    public void onRecordStateChanged(NagagiRecordStateChangedEvent event) {
        if (event == null || event.recordId() == null) {
            return;
        }
        for (ActiveNagagiSession session : sessions.values()) {
            List<DetectionRecord> matching = new ArrayList<>();
            synchronized (session.stateLock) {
                for (DetectionRecord det : session.detectionsById.values()) {
                    if (event.recordId().equals(det.recordId())) {
                        matching.add(det);
                    }
                }
            }
            for (DetectionRecord det : matching) {
                DetectionItem fresh = persistenceService.buildDetectionItem(det);
                session.appendEvent("detection_updated", fresh);
            }
        }
    }

    public SessionAcceptedResponse createSession(LoginUser loginUser, MultipartFile file, String rawRequestId) {
        if (shuttingDown.get()) {
            throw NagagiException.serviceUnavailable("SERVER_SHUTTING_DOWN", "서버가 종료 중입니다.");
        }

        AuthorizedAdminBranch admin = persistenceService.resolveAuthorizedAdmin(loginUser);
        if (file == null || file.isEmpty()) {
            throw NagagiException.badRequest("INVALID_VIDEO_FILE", "출구 분석용 영상 파일이 필요합니다.");
        }
        if (rawRequestId == null || rawRequestId.isBlank()) {
            throw NagagiException.badRequest("INVALID_REQUEST_ID", "requestId가 필요합니다.");
        }
        String requestId = rawRequestId.trim();
        if (requestId.length() > 64) {
            throw NagagiException.badRequest("INVALID_REQUEST_ID", "requestId 길이가 64자를 초과했습니다.");
        }

        OwnerRequestKey reqKey = new OwnerRequestKey(admin.adminId(), admin.branchId(), requestId);
        String existingSid = sessionIdByRequest.get(reqKey);
        if (existingSid != null) {
            ActiveNagagiSession existing = sessions.get(existingSid);
            if (existing != null) {
                return new SessionAcceptedResponse(
                        existing.sessionId,
                        existing.getStatus(),
                        existing.getLastSeq(),
                        resolveMediaUrl(existing));
            }
        }

        synchronized (capacityLock) {
            cleanupExpiredSessionsLocked();
            if (sessions.size() >= maxStoredSessions) {
                evictOldestFinishedSessionsLocked(sessions.size() - maxStoredSessions + 1, null);
            }
            long maxDisk = mediaStorageService.getMaxStorageDiskBytes();
            if (trackedDiskBytes.get() >= maxDisk) {
                reclaimDiskSpaceLocked(maxDisk - 1L, null);
            }
            if (trackedDiskBytes.get() >= maxDisk) {
                throw NagagiException.insufficientStorage(
                        "STORAGE_LIMIT_EXCEEDED", "나가기 분석 영상 디스크 보관 한도에 도달했습니다.");
            }
            if (!tryAcquireActiveSlot()) {
                throw NagagiException.tooManyRequests(
                        "CONCURRENCY_LIMIT_EXCEEDED", "동시 나가기 분석 작업 한도를 초과했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        String sessionId = UUID.randomUUID().toString();
        StoredMediaFile storedMedia = null;
        boolean mediaReserved = false;
        ActiveNagagiSession session = null;
        boolean submitted = false;
        try {
            storedMedia = mediaStorageService.saveUploadedVideo(sessionId, file);
            synchronized (capacityLock) {
                long maxDisk = mediaStorageService.getMaxStorageDiskBytes();
                long targetBeforeAdd = maxDisk - storedMedia.sizeBytes();
                if (trackedDiskBytes.get() > targetBeforeAdd) {
                    reclaimDiskSpaceLocked(targetBeforeAdd, sessionId);
                }
                if (trackedDiskBytes.get() + storedMedia.sizeBytes() > maxDisk) {
                    throw NagagiException.insufficientStorage(
                            "STORAGE_LIMIT_EXCEEDED", "나가기 분석 영상 디스크 보관 한도를 초과했습니다.");
                }
                trackedDiskBytes.addAndGet(storedMedia.sizeBytes());
                mediaReserved = true;
            }

            String filename = safeFilename(file.getOriginalFilename(), "exit-gate.mp4");
            MediaType mediaType = MediaTypeFactory.getMediaType(filename)
                    .orElse(MediaType.parseMediaType("video/mp4"));

            String mediaUrl = buildMediaUrl(sessionId);
            session = new ActiveNagagiSession(
                    sessionId,
                    admin.adminId(),
                    admin.branchId(),
                    reqKey,
                    storedMedia.path(),
                    filename,
                    mediaType,
                    maxEventsPerSession);

            long startedSeq = session.appendEvent(
                    "started",
                    new StartedEventData(STATUS_ACCEPTED, admin.branchId(), mediaUrl));

            sessions.put(sessionId, session);
            latestByOwner.put(new AdminBranchKey(admin.adminId(), admin.branchId()), session);
            sessionIdByRequest.put(reqKey, sessionId);

            ActiveNagagiSession taskSession = session;
            session.workerFuture = sessionExecutor.submit(() -> runSession(taskSession));
            submitted = true;

            return new SessionAcceptedResponse(sessionId, STATUS_ACCEPTED, startedSeq, mediaUrl);
        } catch (NagagiException e) {
            throw e;
        } catch (IOException e) {
            throw new NagagiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "MEDIA_STORAGE_ERROR",
                    "업로드 영상을 서버 저장소에 보관하지 못했습니다.");
        } finally {
            if (!submitted) {
                if (session != null) {
                    sessions.remove(session.sessionId, session);
                    latestByOwner.remove(new AdminBranchKey(session.adminId, session.branchId), session);
                    sessionIdByRequest.remove(reqKey, session.sessionId);
                    releaseActiveSlotOnce(session);
                    session.workerRunning.set(false);
                } else {
                    activeSessionCount.decrementAndGet();
                }
                if (storedMedia != null) {
                    NagagiMediaStorageService.deleteQuietly(storedMedia.path());
                    if (mediaReserved) {
                        trackedDiskBytes.addAndGet(-storedMedia.sizeBytes());
                    }
                }
            }
        }
    }

    public Optional<SessionDetailResponse> getLatestSession(LoginUser loginUser) {
        AuthorizedAdminBranch admin = persistenceService.resolveAuthorizedAdmin(loginUser);
        ActiveNagagiSession session = latestByOwner.get(new AdminBranchKey(admin.adminId(), admin.branchId()));
        if (session == null) {
            return Optional.empty();
        }
        return Optional.of(buildSessionDetail(session));
    }

    public SessionDetailResponse getSessionDetail(LoginUser loginUser, String sessionId) {
        ActiveNagagiSession session = requireOwnedSession(loginUser, sessionId);
        return buildSessionDetail(session);
    }

    public void streamEvents(
            LoginUser loginUser, String sessionId, long afterSeq, HttpServletResponse response) {
        if (afterSeq < 0) {
            throw NagagiException.badRequest("INVALID_AFTER_SEQ", "afterSeq는 0 이상이어야 합니다.");
        }
        ActiveNagagiSession active = requireOwnedSession(loginUser, sessionId);

        if (!active.tryAcquireSubscriber(maxSubscribersPerSession)) {
            throw NagagiException.tooManyRequests(
                    "TOO_MANY_SUBSCRIBERS", "동일 세션의 동시 이벤트 구독 한도를 초과했습니다.");
        }

        try {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/x-ndjson;charset=UTF-8");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
            response.setHeader("X-Accel-Buffering", "no");
            try {
                response.flushBuffer();
            } catch (IOException clientDisconnected) {
                return;
            }
            streamInMemoryEvents(active, afterSeq, response);
        } finally {
            active.activeSubscribers.decrementAndGet();
        }
    }

    public void streamMedia(
            LoginUser loginUser,
            String sessionId,
            String rangeHeader,
            boolean headOnly,
            HttpServletResponse response) {
        ActiveNagagiSession active = requireOwnedSession(loginUser, sessionId);
        Path mediaFile;
        MediaType mediaType;
        synchronized (active.stateLock) {
            mediaFile = active.mediaFile;
            mediaType = active.mediaType;
            active.activeMediaReaders.incrementAndGet();
        }
        try {
            mediaStorageService.streamMedia(mediaFile, mediaType, rangeHeader, headOnly, response);
        } finally {
            active.activeMediaReaders.decrementAndGet();
        }
    }

    public DetectionItem exitDetection(
            LoginUser loginUser, String sessionId, String detectionId, AdminExitRequest request) {
        if (request == null || request.requestId() == null || request.requestId().isBlank()) {
            throw NagagiException.badRequest("INVALID_REQUEST_ID", "requestId가 필요합니다.");
        }
        ActiveNagagiSession session = requireOwnedSession(loginUser, sessionId);
        DetectionRecord det;
        synchronized (session.stateLock) {
            det = session.detectionsById.get(detectionId);
        }
        if (det == null) {
            throw NagagiException.notFound("DETECTION_NOT_FOUND", "해당 세션에서 번호판 인식 행을 찾을 수 없습니다.");
        }
        return persistenceService.executeAdminExit(loginUser, det);
    }

    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        ActiveNagagiSession active = requireOwnedSession(loginUser, sessionId);

        boolean performedCancel = false;
        String resultingStatus;
        StreamHandle handleToAbort = null;
        synchronized (active.stateLock) {
            if (active.canceled.get()) {
                return new SessionCancelResponse(sessionId, STATUS_CANCELED);
            }
            if (active.isTerminal()) {
                return new SessionCancelResponse(sessionId, active.status);
            }
            active.canceled.set(true);
            active.status = STATUS_CANCELED;
            handleToAbort = active.activeStreamHandle;
            performedCancel = true;
            resultingStatus = active.status;
        }

        if (performedCancel) {
            if (handleToAbort != null) {
                handleToAbort.abort();
            }
            active.abortActiveStreamHandle();
            Future<?> future = active.workerFuture;
            boolean canceledBeforeStart = future != null && future.cancel(true) && !active.workerStarted.get();
            if (canceledBeforeStart) {
                finalizeTerminalSession(active, STATUS_CANCELED, null, null);
                active.workerRunning.set(false);
                releaseActiveSlotOnce(active);
            }
        }
        return new SessionCancelResponse(sessionId, resultingStatus);
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        cleanupExecutor.shutdownNow();
        for (ActiveNagagiSession session : sessions.values()) {
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            session.markStreamDone();
            deleteSessionMedia(session);
        }
        sessions.clear();
        latestByOwner.clear();
        sessionIdByRequest.clear();
        sessionExecutor.shutdownNow();
    }

    private void runSession(ActiveNagagiSession session) {
        session.workerStarted.set(true);
        try {
            synchronized (session.stateLock) {
                if (session.canceled.get()) {
                    finalizeTerminalSession(session, STATUS_CANCELED, null, null);
                    return;
                }
                session.status = STATUS_RUNNING;
            }

            StreamHandle handle = new StreamHandle();
            if (!session.activateStreamHandle(handle)) {
                finalizeTerminalSession(session, STATUS_CANCELED, null, null);
                return;
            }

            StreamOutcome outcome;
            try {
                outcome = pythonClient.streamPlateOcr(
                        session.sessionId,
                        session.mediaFile,
                        session.mediaFilename,
                        session.mediaType,
                        handle,
                        event -> handlePythonEvent(session, event));
            } finally {
                session.clearStreamHandle(handle);
            }

            if (session.canceled.get() || outcome.status() == OutcomeStatus.CANCELED) {
                finalizeTerminalSession(session, STATUS_CANCELED, null, null);
                return;
            }
            if (outcome.status() == OutcomeStatus.FAILED) {
                String code = outcome.errorCode() != null ? outcome.errorCode() : "UPSTREAM_ERROR";
                String message = outcome.errorMessage() != null
                        ? outcome.errorMessage()
                        : "Python 출구 번호판 OCR 분석에 실패했습니다.";
                emitErrorAndFinalizeFailed(session, code, message);
                return;
            }
            if (outcome.status() == OutcomeStatus.HANDLED_FAILURE) {
                synchronized (session.stateLock) {
                    if (!session.terminalFinalized) {
                        finalizeTerminalSession(
                                session,
                                STATUS_FAILED,
                                session.errorCode != null ? session.errorCode : "PYTHON_ERROR",
                                session.errorMessage != null ? session.errorMessage : "Python 분석 오류가 발생했습니다.");
                    }
                }
                return;
            }

            finalizeTerminalSession(session, STATUS_COMPLETED, null, null);
        } catch (Throwable unexpected) {
            if (session.canceled.get()) {
                finalizeTerminalSession(session, STATUS_CANCELED, null, null);
            } else {
                log.error("나가기 분석 세션 처리 중 오류 sessionId={}", session.sessionId, unexpected);
                emitErrorAndFinalizeFailed(session, "INTERNAL_ERROR", "출구 번호판 분석 처리 중 내부 오류가 발생했습니다.");
            }
        } finally {
            session.abortActiveStreamHandle();
            session.workerRunning.set(false);
            releaseActiveSlotOnce(session);
            session.markStreamDone();
        }
    }

    private StreamDecision handlePythonEvent(ActiveNagagiSession session, PythonPlateEvent event) {
        LocalDateTime receivedAtSeoul = persistenceService.nowSeoul();

        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.seenPythonSeqs.add(event.seq())) {
                return StreamDecision.CONTINUE;
            }
            if (session.seenPythonSeqs.size() > maxSeenPythonSeqs) {
                session.errorCode = "SEQ_TRACKING_LIMIT_EXCEEDED";
                session.errorMessage = "Python 이벤트 시퀀스 추적 한도를 초과했습니다.";
                return StreamDecision.HANDLED_FAILURE;
            }
        }

        return switch (event.type()) {
            case "started" -> {
                synchronized (session.stateLock) {
                    if (!session.canceled.get() && !session.isTerminal()) {
                        session.status = STATUS_RUNNING;
                    }
                }
                yield StreamDecision.CONTINUE;
            }
            case "progress" -> handleProgress(session, event.data());
            case "plate_confirmed" -> handlePlateConfirmed(session, event, receivedAtSeoul);
            case "plate_unreadable" -> handlePlateUnreadable(session, event, receivedAtSeoul);
            case "completed" -> {
                synchronized (session.stateLock) {
                    if (!session.canceled.get() && !session.isTerminal()) {
                        session.progress = 100;
                    }
                }
                yield StreamDecision.COMPLETED;
            }
            case "error" -> handlePythonError(session, event.data());
            default -> StreamDecision.CONTINUE;
        };
    }

    private StreamDecision handleProgress(ActiveNagagiSession session, JsonNode data) {
        int progress = parseProgress(data);
        Long processedUntilMs = parseOptionalNonNegativeLong(data.path("processedUntilMs"));
        if (processedUntilMs == null) {
            processedUntilMs = parseOptionalNonNegativeLong(data.path("videoTimeMs"));
        }
        long nowMs = System.currentTimeMillis();
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            int effectiveProgress = Math.max(session.progress, Math.min(99, progress));
            boolean shouldEmit = (effectiveProgress != session.progress)
                    && (nowMs - session.lastProgressEmittedMs >= progressThrottleMs || effectiveProgress >= 99);
            session.progress = effectiveProgress;
            if (shouldEmit) {
                session.lastProgressEmittedMs = nowMs;
                session.appendEvent("progress", new ProgressEventData(effectiveProgress, processedUntilMs));
            }
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handlePlateConfirmed(
            ActiveNagagiSession session, PythonPlateEvent event, LocalDateTime recognizedAtSeoul) {
        JsonNode data = event.data();
        String detectionId = extractOptionalText(data, "detectionId");
        if (detectionId == null) detectionId = "det-" + event.seq();
        String plateNumber = extractOptionalText(data, "plateNumber");
        Long videoTimeMs = parseOptionalNonNegativeLong(data.path("videoTimeMs"));

        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) return StreamDecision.CANCELED;
            if (!session.seenDetectionIds.add(detectionId)) return StreamDecision.CONTINUE;
        }

        ConfirmedMatchResult result = persistenceService.matchConfirmedDetection(
                new ConfirmedDetectionCommand(
                        session.sessionId,
                        session.branchId,
                        detectionId,
                        plateNumber,
                        videoTimeMs,
                        recognizedAtSeoul));

        synchronized (session.stateLock) {
            session.detectionsById.put(detectionId, result.detection());
        }
        session.appendEvent("detection_updated", result.item());

        if (result.shouldTriggerPush()) {
            pushService.requestPaymentPushAsync(result.detection().recordId(), result.detection().memberId());
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handlePlateUnreadable(
            ActiveNagagiSession session, PythonPlateEvent event, LocalDateTime recognizedAtSeoul) {
        JsonNode data = event.data();
        String detectionId = extractOptionalText(data, "detectionId");
        if (detectionId == null) detectionId = "det-" + event.seq();
        Long videoTimeMs = parseOptionalNonNegativeLong(data.path("videoTimeMs"));
        String reason = extractOptionalText(data, "reason");
        if (reason == null) reason = "번호판을 인식하지 못했습니다.";

        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) return StreamDecision.CANCELED;
            if (!session.seenDetectionIds.add(detectionId)) return StreamDecision.CONTINUE;
        }

        DetectionRecord det = new DetectionRecord(
                detectionId, null, NagagiPersistenceService.RECOGNITION_UNREADABLE,
                videoTimeMs, recognizedAtSeoul, null, null, null, reason);
        synchronized (session.stateLock) {
            session.detectionsById.put(detectionId, det);
        }
        session.appendEvent("detection_updated", persistenceService.buildDetectionItem(det));
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handlePythonError(ActiveNagagiSession session, JsonNode data) {
        String code = extractOptionalText(data, "code");
        if (code == null) code = "PYTHON_ERROR";
        String message = extractOptionalText(data, "message");
        if (message == null) message = "Python 출구 번호판 OCR 분석 중 오류가 발생했습니다.";
        emitErrorAndFinalizeFailed(session, code, message);
        return StreamDecision.HANDLED_FAILURE;
    }

    private void emitErrorAndFinalizeFailed(ActiveNagagiSession session, String code, String message) {
        session.appendEvent("error", new ErrorEventData(code, message));
        finalizeTerminalSession(session, STATUS_FAILED, code, message);
    }

    private void finalizeTerminalSession(
            ActiveNagagiSession session, String finalStatus, String errorCode, String errorMessage) {
        synchronized (session.stateLock) {
            if (session.terminalFinalized) return;
            session.terminalFinalized = true;
            session.status = finalStatus;
            session.errorCode = errorCode;
            session.errorMessage = errorMessage;
            if (STATUS_COMPLETED.equals(finalStatus)) {
                session.progress = 100;
            }
            session.finishedInstant = Instant.now();
            String mediaUrl = hasReadableFile(session.mediaFile) ? buildMediaUrl(session.sessionId) : null;
            session.appendEvent(
                    "completed",
                    new CompletedEventData(finalStatus, session.progress, mediaUrl, errorCode, errorMessage));
        }
        session.markStreamDone();
    }

    private SessionDetailResponse buildSessionDetail(ActiveNagagiSession session) {
        List<DetectionRecord> snapshotRows;
        String status;
        int progress;
        long lastSeq;
        String mediaUrl;
        synchronized (session.stateLock) {
            status = session.status;
            progress = session.progress;
            lastSeq = session.getLastSeq();
            mediaUrl = hasReadableFile(session.mediaFile) ? buildMediaUrl(session.sessionId) : null;
            snapshotRows = new ArrayList<>(session.detectionsById.values());
        }
        List<DetectionItem> items = new ArrayList<>(snapshotRows.size());
        for (DetectionRecord row : snapshotRows) {
            items.add(persistenceService.buildDetectionItem(row));
        }
        return new SessionDetailResponse(session.sessionId, status, progress, lastSeq, mediaUrl, items);
    }

    private void streamInMemoryEvents(
            ActiveNagagiSession session, long afterSeq, HttpServletResponse response) {
        long cursor = afterSeq;
        while (!shuttingDown.get()) {
            List<StreamEventEnvelope> batch = new ArrayList<>();
            boolean done;
            synchronized (session.eventLogLock) {
                for (StreamEventEnvelope env : session.eventLog) {
                    if (env.seq() > cursor) batch.add(env);
                }
                if (batch.isEmpty()) {
                    if (session.streamDone) return;
                    try {
                        session.eventLogLock.wait(SUBSCRIBER_WAIT_MS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    continue;
                }
                cursor = batch.get(batch.size() - 1).seq();
                done = session.streamDone && cursor >= session.lastSeq;
            }

            try {
                OutputStream out = response.getOutputStream();
                for (StreamEventEnvelope env : batch) {
                    out.write(eventWriter.writeValueAsBytes(env));
                    out.write('\n');
                }
                out.flush();
                response.flushBuffer();
            } catch (IOException clientDisconnected) {
                return;
            }

            if (done) return;
        }
    }

    private ActiveNagagiSession requireOwnedSession(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            persistenceService.resolveAuthorizedAdmin(loginUser);
            throw NagagiException.notFound("SESSION_NOT_FOUND", "나가기 분석 세션을 찾을 수 없습니다.");
        }
        ActiveNagagiSession session = sessions.get(sessionId);
        if (session == null) {
            persistenceService.resolveAuthorizedAdmin(loginUser);
            throw NagagiException.notFound("SESSION_NOT_FOUND", "나가기 분석 세션을 찾을 수 없습니다.");
        }
        persistenceService.verifyAdminSessionOwnership(loginUser, session.adminId, session.branchId);
        return session;
    }

    private void cleanupExpiredSessionsSafe() {
        try {
            synchronized (capacityLock) {
                cleanupExpiredSessionsLocked();
            }
        } catch (Throwable ignored) {
        }
    }

    private void cleanupExpiredSessionsLocked() {
        Instant now = Instant.now();
        for (ActiveNagagiSession session : List.copyOf(sessions.values())) {
            boolean expired;
            synchronized (session.stateLock) {
                if (session.workerRunning.get() || !session.isTerminal() || session.finishedInstant == null
                        || session.activeSubscribers.get() > 0 || session.activeMediaReaders.get() > 0) {
                    continue;
                }
                Duration ttl = STATUS_COMPLETED.equals(session.status) ? completedSessionTtl : finishedSessionTtl;
                expired = Duration.between(session.finishedInstant, now).compareTo(ttl) >= 0;
            }
            if (expired) {
                evictSessionLocked(session);
            }
        }
    }

    private void evictOldestFinishedSessionsLocked(int count, String protectedSessionId) {
        if (count <= 0) return;
        List<ActiveNagagiSession> candidates = new ArrayList<>();
        for (ActiveNagagiSession s : sessions.values()) {
            if (s.sessionId.equals(protectedSessionId)) continue;
            synchronized (s.stateLock) {
                if (!s.workerRunning.get() && s.isTerminal()
                        && s.activeSubscribers.get() == 0 && s.activeMediaReaders.get() == 0) {
                    candidates.add(s);
                }
            }
        }
        candidates.sort(Comparator.comparing(s -> s.finishedInstant == null ? Instant.EPOCH : s.finishedInstant));
        for (int i = 0; i < candidates.size() && i < count; i++) {
            evictSessionLocked(candidates.get(i));
        }
    }

    private void reclaimDiskSpaceLocked(long targetBytes, String protectedSessionId) {
        List<ActiveNagagiSession> candidates = new ArrayList<>();
        for (ActiveNagagiSession s : sessions.values()) {
            if (s.sessionId.equals(protectedSessionId)) continue;
            synchronized (s.stateLock) {
                if (!s.workerRunning.get() && s.isTerminal()
                        && s.activeSubscribers.get() == 0 && s.activeMediaReaders.get() == 0) {
                    candidates.add(s);
                }
            }
        }
        candidates.sort(Comparator.comparing(s -> s.finishedInstant == null ? Instant.EPOCH : s.finishedInstant));
        for (ActiveNagagiSession c : candidates) {
            if (trackedDiskBytes.get() <= targetBytes) break;
            evictSessionLocked(c);
        }
    }

    private void evictSessionLocked(ActiveNagagiSession session) {
        sessions.remove(session.sessionId, session);
        latestByOwner.remove(new AdminBranchKey(session.adminId, session.branchId), session);
        sessionIdByRequest.remove(session.ownerRequestKey, session.sessionId);
        deleteSessionMedia(session);
    }

    private void deleteSessionMedia(ActiveNagagiSession session) {
        Path media;
        synchronized (session.stateLock) {
            media = session.mediaFile;
            session.mediaFile = null;
        }
        if (media != null) {
            long freed = NagagiMediaStorageService.deleteAndMeasureFreedBytes(media);
            if (freed > 0L) {
                trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - freed));
            }
        }
    }

    private String resolveMediaUrl(ActiveNagagiSession active) {
        synchronized (active.stateLock) {
            return hasReadableFile(active.mediaFile) ? buildMediaUrl(active.sessionId) : null;
        }
    }

    private static String buildMediaUrl(String sessionId) {
        return BASE_PATH + "/sessions/" + sessionId + "/media";
    }

    private boolean tryAcquireActiveSlot() {
        while (true) {
            int current = activeSessionCount.get();
            if (current >= maxActiveSessions) return false;
            if (activeSessionCount.compareAndSet(current, current + 1)) return true;
        }
    }

    private void releaseActiveSlotOnce(ActiveNagagiSession session) {
        if (session.slotReleased.compareAndSet(false, true)) {
            activeSessionCount.decrementAndGet();
        }
    }

    private static int parseProgress(JsonNode data) {
        if (data == null) return 0;
        JsonNode p = data.path("progress");
        if (p.isMissingNode() || p.isNull()) p = data.path("percent");
        if (p.isNumber() && Double.isFinite(p.asDouble())) {
            double v = p.asDouble();
            if (v > 0.0 && v <= 1.0 && !p.isIntegralNumber()) return (int) Math.round(v * 100.0);
            return (int) Math.max(0L, Math.min(100L, Math.round(v)));
        }
        return 0;
    }

    private static String extractOptionalText(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        String text = value.asString("").trim();
        return text.isEmpty() ? null : text;
    }

    private static Long parseOptionalNonNegativeLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (node.isIntegralNumber()) {
            long val = node.asLong();
            return val >= 0L ? val : null;
        }
        if (node.isNumber()) {
            double val = node.asDouble();
            if (Double.isFinite(val) && val >= 0.0) return Math.round(val);
        }
        return null;
    }

    private static boolean hasReadableFile(Path path) {
        return path != null && Files.isRegularFile(path) && Files.isReadable(path);
    }

    private static String safeFilename(String original, String fallback) {
        if (original == null || original.isBlank()) return fallback;
        String base = Path.of(original).getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
        return base.isBlank() ? fallback : base;
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger seq = new AtomicInteger(1);
        return runnable -> {
            Thread t = new Thread(runnable, prefix + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    private record AdminBranchKey(Long adminId, Long branchId) {
    }

    private record OwnerRequestKey(Long adminId, Long branchId, String requestId) {
    }

    private static final class ActiveNagagiSession {
        final String sessionId;
        final Long adminId;
        final Long branchId;
        final OwnerRequestKey ownerRequestKey;
        final String mediaFilename;
        final MediaType mediaType;
        final int maxEventsPerSession;

        final Object stateLock = new Object();
        final Object eventLogLock = new Object();
        final AtomicBoolean canceled = new AtomicBoolean(false);
        final AtomicBoolean workerStarted = new AtomicBoolean(false);
        final AtomicBoolean workerRunning = new AtomicBoolean(true);
        final AtomicBoolean slotReleased = new AtomicBoolean(false);
        final AtomicInteger activeSubscribers = new AtomicInteger(0);
        final AtomicInteger activeMediaReaders = new AtomicInteger(0);

        final List<StreamEventEnvelope> eventLog = new ArrayList<>();
        final Set<Long> seenPythonSeqs = new HashSet<>();
        final Set<String> seenDetectionIds = new HashSet<>();
        final Map<String, DetectionRecord> detectionsById = new LinkedHashMap<>();

        volatile Future<?> workerFuture;
        StreamHandle activeStreamHandle;
        Path mediaFile;

        String status = STATUS_ACCEPTED;
        int progress = 0;
        long lastProgressEmittedMs = 0L;
        String errorCode;
        String errorMessage;
        boolean terminalFinalized;
        boolean streamDone;
        long lastSeq = 0L;
        Instant finishedInstant;

        ActiveNagagiSession(
                String sessionId,
                Long adminId,
                Long branchId,
                OwnerRequestKey ownerRequestKey,
                Path mediaFile,
                String mediaFilename,
                MediaType mediaType,
                int maxEventsPerSession) {
            this.sessionId = sessionId;
            this.adminId = adminId;
            this.branchId = branchId;
            this.ownerRequestKey = ownerRequestKey;
            this.mediaFile = mediaFile;
            this.mediaFilename = mediaFilename;
            this.mediaType = mediaType;
            this.maxEventsPerSession = maxEventsPerSession;
        }

        String getStatus() {
            synchronized (stateLock) {
                return status;
            }
        }

        boolean isTerminal() {
            return STATUS_COMPLETED.equals(status) || STATUS_FAILED.equals(status) || STATUS_CANCELED.equals(status);
        }

        long appendEvent(String type, Object data) {
            synchronized (eventLogLock) {
                long seq = ++lastSeq;
                if (eventLog.size() >= maxEventsPerSession) {
                    eventLog.remove(0);
                }
                eventLog.add(StreamEventEnvelope.of(sessionId, seq, type, data));
                eventLogLock.notifyAll();
                return seq;
            }
        }

        long getLastSeq() {
            synchronized (eventLogLock) {
                return lastSeq;
            }
        }

        void markStreamDone() {
            synchronized (eventLogLock) {
                streamDone = true;
                eventLogLock.notifyAll();
            }
        }

        boolean tryAcquireSubscriber(int maxSubscribers) {
            while (true) {
                int current = activeSubscribers.get();
                if (current >= maxSubscribers) return false;
                if (activeSubscribers.compareAndSet(current, current + 1)) return true;
            }
        }

        boolean activateStreamHandle(StreamHandle handle) {
            synchronized (stateLock) {
                if (canceled.get() || isTerminal()) return false;
                this.activeStreamHandle = handle;
                return true;
            }
        }

        void clearStreamHandle(StreamHandle handle) {
            synchronized (stateLock) {
                if (this.activeStreamHandle == handle) this.activeStreamHandle = null;
            }
        }

        void abortActiveStreamHandle() {
            StreamHandle handle;
            synchronized (stateLock) {
                handle = this.activeStreamHandle;
                this.activeStreamHandle = null;
            }
            if (handle != null) handle.abort();
        }
    }
}
