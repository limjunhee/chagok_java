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
import java.util.List;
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
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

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
import com.example.chagok.nagagi.entity.NagagiSessionEntity;
import com.example.chagok.nagagi.service.NagagiMediaStorageService.StoredMediaFile;
import com.example.chagok.nagagi.service.NagagiPersistenceService.AdminExitOutcome;
import com.example.chagok.nagagi.service.NagagiPersistenceService.AuthorizedAdminBranch;
import com.example.chagok.nagagi.service.NagagiPersistenceService.ConfirmedDetectionCommand;
import com.example.chagok.nagagi.service.NagagiPersistenceService.DetectionProcessOutcome;
import com.example.chagok.nagagi.service.NagagiPersistenceService.SessionDetectionProjection;
import com.example.chagok.nagagi.service.NagagiPersistenceService.UnreadableDetectionCommand;
import com.example.chagok.nagagi.service.NagagiPythonClient.OutcomeStatus;
import com.example.chagok.nagagi.service.NagagiPythonClient.PythonPlateEvent;
import com.example.chagok.nagagi.service.NagagiPythonClient.StreamDecision;
import com.example.chagok.nagagi.service.NagagiPythonClient.StreamHandle;
import com.example.chagok.nagagi.service.NagagiPythonClient.StreamOutcome;
import com.example.chagok.config.jwt.LoginUser;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 관리자 "나가기" 세션 오케스트레이션 서비스.
 * - 서버 전용 executor가 Python OCR 분석 수명을 소유하며, 이벤트 구독 해제/페이지 이동으로 취소되지 않는다.
 * - Python seq와 클라이언트용 Spring seq를 분리해 단조 증가 및 재연결 재전송(afterSeq)을 보장한다.
 * - plate_confirmed 최초 수신 즉시 서버 Clock(Asia/Seoul) 시각을 recognizedAt으로 확정한다.
 */
@Slf4j
@Service
public class NagagiSessionService {

    public static final String BASE_PATH = "/api/admin/nagagi/v1";
    private static final long SUBSCRIBER_WAIT_MS = 5_000L;

    private final NagagiPersistenceService persistenceService;
    private final NagagiPythonClient pythonClient;
    private final NagagiMediaStorageService mediaStorageService;
    private final NagagiPushService pushService;
    private final ObjectWriter eventWriter;

    private final int maxActiveSessions;
    private final int maxInMemorySessions;
    private final int maxEventsPerSession;
    private final int maxSeenPythonSeqs;
    private final int maxSubscribersPerSession;
    private final long progressThrottleMs;
    private final Duration mediaRetention;
    private final Duration sessionRetention;
    private final Duration inMemorySessionTtl;

    private final ExecutorService sessionExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, ActiveNagagiSession> activeSessions = new ConcurrentHashMap<>();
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
            @Value("${app.nagagi.max-in-memory-sessions:50}") int maxInMemorySessions,
            @Value("${app.nagagi.max-events-per-session:10000}") int maxEventsPerSession,
            @Value("${app.nagagi.max-seen-python-seqs:40000}") int maxSeenPythonSeqs,
            @Value("${app.nagagi.max-subscribers-per-session:8}") int maxSubscribersPerSession,
            @Value("${app.nagagi.progress-throttle-ms:250}") long progressThrottleMs,
            @Value("${app.nagagi.media-retention:PT2H}") String mediaRetention,
            @Value("${app.nagagi.session-retention:PT24H}") String sessionRetention,
            @Value("${app.nagagi.in-memory-session-ttl:PT30M}") String inMemorySessionTtl,
            @Value("${app.nagagi.cleanup-interval:PT1M}") String cleanupInterval) {
        this.persistenceService = persistenceService;
        this.pythonClient = pythonClient;
        this.mediaStorageService = mediaStorageService;
        this.pushService = pushService;
        this.eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        this.maxInMemorySessions = Math.max(this.maxActiveSessions, maxInMemorySessions);
        this.maxEventsPerSession = Math.max(16, maxEventsPerSession);
        this.maxSeenPythonSeqs = Math.max(this.maxEventsPerSession, maxSeenPythonSeqs);
        this.maxSubscribersPerSession = Math.max(1, maxSubscribersPerSession);
        this.progressThrottleMs = Math.max(0L, progressThrottleMs);
        this.mediaRetention = Duration.parse(mediaRetention);
        this.sessionRetention = Duration.parse(sessionRetention);
        this.inMemorySessionTtl = Duration.parse(inMemorySessionTtl);

        this.sessionExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions, daemonThreadFactory("nagagi-session-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("nagagi-cleanup-"));

        long cleanupPeriodMs = Math.max(1_000L, Duration.parse(cleanupInterval).toMillis());
        this.cleanupExecutor.scheduleWithFixedDelay(
                this::cleanupExpiredResourcesSafe,
                cleanupPeriodMs,
                cleanupPeriodMs,
                TimeUnit.MILLISECONDS);
    }

    /**
     * 서버 재시작 시 이전 프로세스에서 실행 중이던 ACCEPTED/RUNNING 세션을 FAILED(SERVER_RESTARTED)로 구분 확정한다.
     * 완료된 세션은 복원하더라도 OCR/FCM/출차를 재실행하지 않는다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedSessionsOnStartup() {
        List<NagagiSessionEntity> interrupted = persistenceService.findInFlightSessions();
        if (interrupted != null) {
            for (NagagiSessionEntity session : interrupted) {
                persistenceService.updateSessionState(
                        session.getSessionId(),
                        NagagiSessionEntity.STATUS_FAILED,
                        null,
                        null,
                        "SERVER_RESTARTED",
                        "서버 재시작으로 출구 번호판 분석이 중단되었습니다.",
                        true,
                        true,
                        null);
            }
        }
    }

    /**
     * 결제 성공 자동 출차, 관리자 출차, FCM 발송 상태 변경 후 활성 세션 구독자에게 detection_updated를 즉시 전파한다.
     */
    @EventListener
    public void onRecordStateChanged(NagagiRecordStateChangedEvent event) {
        if (event == null || event.recordId() == null) {
            return;
        }
        List<SessionDetectionProjection> affected = persistenceService.findDetectionsByRecordId(event.recordId());
        for (SessionDetectionProjection proj : affected) {
            ActiveNagagiSession active = activeSessions.get(proj.sessionId());
            if (active == null) {
                continue;
            }
            long seq = active.appendEvent("detection_updated", proj.detection());
            persistenceService.updateSessionState(
                    active.sessionId, null, null, seq, null, null, false, false, null);
        }
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            MultipartFile file,
            String rawRequestId) {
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

        // 동일 관리자·지점·requestId 중복 업로드 멱등 처리
        Optional<NagagiSessionEntity> existing = persistenceService
                .findSessionByOwnerAndRequestId(admin.adminId(), admin.branchId(), requestId);
        if (existing.isPresent()) {
            NagagiSessionEntity e = existing.get();
            ActiveNagagiSession active = activeSessions.get(e.getSessionId());
            long lastSeq = active != null ? active.getLastSeq() : e.getLastSeq();
            String status = active != null ? active.getStatus() : e.getAnalysisStatus();
            return new SessionAcceptedResponse(
                    e.getSessionId(),
                    status,
                    lastSeq,
                    resolveMediaUrl(e, active));
        }

        synchronized (capacityLock) {
            cleanupExpiredMediaAndMemoryLocked();
            if (activeSessions.size() >= maxInMemorySessions) {
                evictOldestFinishedMemorySessionsLocked(activeSessions.size() - maxInMemorySessions + 1, null);
            }
            long maxDisk = mediaStorageService.getMaxStorageDiskBytes();
            if (trackedDiskBytes.get() >= maxDisk) {
                reclaimMediaDiskSpaceLocked(maxDisk - 1L, null);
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
            // 요청 종료 전에 독립 관리 디렉터리로 영상 복사 (MultipartFile 임시 파일 의존 제거)
            storedMedia = mediaStorageService.saveUploadedVideo(sessionId, file);

            synchronized (capacityLock) {
                long maxDisk = mediaStorageService.getMaxStorageDiskBytes();
                long targetBeforeAdd = maxDisk - storedMedia.sizeBytes();
                if (trackedDiskBytes.get() > targetBeforeAdd) {
                    reclaimMediaDiskSpaceLocked(targetBeforeAdd, sessionId);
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
            LocalDateTime initialMediaExpiresAt = persistenceService.nowSeoul().plus(mediaRetention);

            persistenceService.createSessionRecord(
                    sessionId,
                    admin.adminId(),
                    admin.branchId(),
                    requestId,
                    storedMedia.path().toAbsolutePath().toString(),
                    mediaType.toString(),
                    storedMedia.sizeBytes(),
                    initialMediaExpiresAt);

            String mediaUrl = buildMediaUrl(sessionId);
            session = new ActiveNagagiSession(
                    sessionId,
                    admin.adminId(),
                    admin.branchId(),
                    storedMedia.path(),
                    filename,
                    mediaType,
                    maxEventsPerSession);

            long startedSeq = session.appendEvent(
                    "started",
                    new StartedEventData(NagagiSessionEntity.STATUS_ACCEPTED, admin.branchId(), mediaUrl));
            persistenceService.updateSessionState(
                    sessionId, null, 0, startedSeq, null, null, false, false, null);

            activeSessions.put(sessionId, session);
            ActiveNagagiSession taskSession = session;
            session.workerFuture = sessionExecutor.submit(() -> runSession(taskSession));
            submitted = true;

            return new SessionAcceptedResponse(
                    sessionId,
                    NagagiSessionEntity.STATUS_ACCEPTED,
                    startedSeq,
                    mediaUrl);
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
                    activeSessions.remove(session.sessionId, session);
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
        return persistenceService.findLatestSession(admin.adminId(), admin.branchId())
                .map(this::buildSessionDetail);
    }

    public SessionDetailResponse getSessionDetail(LoginUser loginUser, String sessionId) {
        NagagiSessionEntity entity = persistenceService.requireOwnedSession(loginUser, sessionId);
        return buildSessionDetail(entity);
    }

    public void streamEvents(
            LoginUser loginUser,
            String sessionId,
            long afterSeq,
            HttpServletResponse response) {
        if (afterSeq < 0) {
            throw NagagiException.badRequest("INVALID_AFTER_SEQ", "afterSeq는 0 이상이어야 합니다.");
        }
        NagagiSessionEntity entity = persistenceService.requireOwnedSession(loginUser, sessionId);
        ActiveNagagiSession active = activeSessions.get(sessionId);

        if (active == null) {
            // 메모리에서 내려간 완료/종료 세션 복원: OCR/FCM/출차를 재실행하지 않고 DB 결과만 재전송
            streamPersistedTerminalReplay(entity, afterSeq, response);
            return;
        }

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
                // 구독 연결 종료는 분석 취소 사유가 아니다.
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
        NagagiSessionEntity entity = persistenceService.requireOwnedSession(loginUser, sessionId);
        ActiveNagagiSession active = activeSessions.get(sessionId);

        Path mediaFile;
        MediaType mediaType;
        if (active != null) {
            synchronized (active.stateLock) {
                mediaFile = active.mediaFile;
                mediaType = active.mediaType;
            }
            active.activeMediaReaders.incrementAndGet();
        } else {
            mediaFile = entity.getMediaPath() == null ? null : Path.of(entity.getMediaPath());
            mediaType = parseMediaType(entity.getMediaContentType());
        }

        try {
            mediaStorageService.streamMedia(mediaFile, mediaType, rangeHeader, headOnly, response);
        } finally {
            if (active != null) {
                active.activeMediaReaders.decrementAndGet();
            }
        }
    }

    public DetectionItem exitDetection(
            LoginUser loginUser,
            String sessionId,
            String detectionId,
            AdminExitRequest request) {
        if (request == null) {
            throw NagagiException.badRequest("INVALID_REQUEST", "requestId가 포함된 요청 본문이 필요합니다.");
        }
        AdminExitOutcome outcome = persistenceService.executeAdminExit(
                loginUser, sessionId, detectionId, request.requestId());
        return outcome.detection();
    }

    /**
     * 명시적인 사용자 중단만 처리한다.
     */
    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        NagagiSessionEntity entity = persistenceService.requireOwnedSession(loginUser, sessionId);
        ActiveNagagiSession active = activeSessions.get(sessionId);

        if (active == null) {
            return new SessionCancelResponse(sessionId, entity.getAnalysisStatus());
        }

        boolean performedCancel = false;
        String resultingStatus;
        StreamHandle handleToAbort = null;
        synchronized (active.stateLock) {
            if (active.canceled.get()) {
                return new SessionCancelResponse(sessionId, NagagiSessionEntity.STATUS_CANCELED);
            }
            if (active.isTerminal()) {
                return new SessionCancelResponse(sessionId, active.status);
            }
            active.canceled.set(true);
            active.status = NagagiSessionEntity.STATUS_CANCELED;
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
                finalizeTerminalSession(active, NagagiSessionEntity.STATUS_CANCELED, null, null);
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
        for (ActiveNagagiSession session : activeSessions.values()) {
            boolean wasInFlight;
            synchronized (session.stateLock) {
                wasInFlight = !session.isTerminal() && !session.canceled.get();
            }
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            if (wasInFlight) {
                try {
                    persistenceService.updateSessionState(
                            session.sessionId,
                            NagagiSessionEntity.STATUS_FAILED,
                            null,
                            session.getLastSeq(),
                            "SERVER_SHUTDOWN",
                            "서버 종료로 출구 번호판 분석이 중단되었습니다.",
                            true,
                            true,
                            null);
                } catch (RuntimeException ignored) {
                }
            }
            session.markStreamDone();
        }
        activeSessions.clear();
        sessionExecutor.shutdownNow();
    }

    // --- Background OCR Session Worker ---

    private void runSession(ActiveNagagiSession session) {
        session.workerStarted.set(true);
        try {
            synchronized (session.stateLock) {
                if (session.canceled.get()) {
                    finalizeTerminalSession(session, NagagiSessionEntity.STATUS_CANCELED, null, null);
                    return;
                }
                session.status = NagagiSessionEntity.STATUS_RUNNING;
            }
            persistenceService.updateSessionState(
                    session.sessionId,
                    NagagiSessionEntity.STATUS_RUNNING,
                    null,
                    null,
                    null,
                    null,
                    false,
                    false,
                    null);

            StreamHandle handle = new StreamHandle();
            if (!session.activateStreamHandle(handle)) {
                finalizeTerminalSession(session, NagagiSessionEntity.STATUS_CANCELED, null, null);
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
                finalizeTerminalSession(session, NagagiSessionEntity.STATUS_CANCELED, null, null);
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
                                NagagiSessionEntity.STATUS_FAILED,
                                session.errorCode != null ? session.errorCode : "PYTHON_ERROR",
                                session.errorMessage != null ? session.errorMessage : "Python 분석 오류가 발생했습니다.");
                    }
                }
                return;
            }

            // Python completed 이벤트 정상 수신 시에만 COMPLETED 전환
            finalizeTerminalSession(session, NagagiSessionEntity.STATUS_COMPLETED, null, null);
        } catch (Throwable unexpected) {
            if (session.canceled.get()) {
                finalizeTerminalSession(session, NagagiSessionEntity.STATUS_CANCELED, null, null);
            } else if (shuttingDown.get()) {
                finalizeTerminalSession(
                        session,
                        NagagiSessionEntity.STATUS_FAILED,
                        "SERVER_SHUTDOWN",
                        "서버 종료로 출구 번호판 분석이 중단되었습니다.");
            } else {
                log.error("나가기 분석 세션 처리 중 예기치 못한 오류 sessionId={}", session.sessionId, unexpected);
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
        // 확정 이벤트를 처음 받은 그 순간의 Spring 서버 Clock(Asia/Seoul) 시각을 즉시 확보한다.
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
            case "started" -> handleStarted(session);
            case "progress" -> handleProgress(session, event.data());
            case "plate_confirmed" -> handlePlateConfirmed(session, event, receivedAtSeoul);
            case "plate_unreadable" -> handlePlateUnreadable(session, event, receivedAtSeoul);
            case "completed" -> handleCompleted(session);
            case "error" -> handlePythonError(session, event.data());
            default -> StreamDecision.CONTINUE;
        };
    }

    private StreamDecision handleStarted(ActiveNagagiSession session) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            session.status = NagagiSessionEntity.STATUS_RUNNING;
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleProgress(ActiveNagagiSession session, JsonNode data) {
        int progress = parseProgress(data);
        Long processedUntilMs = parseOptionalNonNegativeLong(data.path("processedUntilMs"));
        if (processedUntilMs == null) {
            processedUntilMs = parseOptionalNonNegativeLong(data.path("videoTimeMs"));
        }

        long nowMs = System.currentTimeMillis();
        boolean shouldEmit;
        int progressToSave = 0;
        long seq = 0L;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            int effectiveProgress = Math.max(session.progress, Math.min(99, progress));
            shouldEmit = (effectiveProgress != session.progress)
                    && (nowMs - session.lastProgressEmittedMs >= progressThrottleMs || effectiveProgress >= 99);
            session.progress = effectiveProgress;
            progressToSave = effectiveProgress;
            if (shouldEmit) {
                session.lastProgressEmittedMs = nowMs;
                seq = session.appendEvent("progress", new ProgressEventData(effectiveProgress, processedUntilMs));
            }
        }

        if (shouldEmit) {
            persistenceService.updateSessionState(
                    session.sessionId, null, progressToSave, seq, null, null, false, false, null);
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handlePlateConfirmed(
            ActiveNagagiSession session,
            PythonPlateEvent event,
            LocalDateTime recognizedAtSeoul) {
        JsonNode data = event.data();
        String detectionId = extractOptionalText(data, "detectionId");
        if (detectionId == null) {
            detectionId = "det-" + event.seq();
        }
        String plateNumber = extractOptionalText(data, "plateNumber");
        Long videoTimeMs = parseOptionalNonNegativeLong(data.path("videoTimeMs"));
        Double confidence = parseOptionalDouble(data.path("confidence"));

        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.seenDetectionIds.add(detectionId)) {
                return StreamDecision.CONTINUE;
            }
        }

        DetectionProcessOutcome outcome = persistenceService.recordConfirmedDetection(
                new ConfirmedDetectionCommand(
                        session.sessionId,
                        session.branchId,
                        event.seq(),
                        detectionId,
                        plateNumber,
                        videoTimeMs,
                        confidence,
                        recognizedAtSeoul));

        if (!outcome.duplicate()) {
            long seq = session.appendEvent("detection_updated", outcome.item());
            persistenceService.updateSessionState(
                    session.sessionId, null, null, seq, null, null, false, false, null);

            // 스냅샷 및 push_request 저장 커밋 이후 OCR 루프를 막지 않고 비동기 FCM 발송
            if (outcome.pushRequestIdToDispatch() != null) {
                pushService.enqueue(outcome.pushRequestIdToDispatch());
            }
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handlePlateUnreadable(
            ActiveNagagiSession session,
            PythonPlateEvent event,
            LocalDateTime recognizedAtSeoul) {
        JsonNode data = event.data();
        String detectionId = extractOptionalText(data, "detectionId");
        if (detectionId == null) {
            detectionId = "det-" + event.seq();
        }
        Long videoTimeMs = parseOptionalNonNegativeLong(data.path("videoTimeMs"));
        Double confidence = parseOptionalDouble(data.path("confidence"));
        String reason = extractOptionalText(data, "reason");

        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.seenDetectionIds.add(detectionId)) {
                return StreamDecision.CONTINUE;
            }
        }

        DetectionProcessOutcome outcome = persistenceService.recordUnreadableDetection(
                new UnreadableDetectionCommand(
                        session.sessionId,
                        event.seq(),
                        detectionId,
                        videoTimeMs,
                        confidence,
                        reason,
                        recognizedAtSeoul));

        if (!outcome.duplicate()) {
            long seq = session.appendEvent("detection_updated", outcome.item());
            persistenceService.updateSessionState(
                    session.sessionId, null, null, seq, null, null, false, false, null);
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleCompleted(ActiveNagagiSession session) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            session.progress = 100;
        }
        return StreamDecision.COMPLETED;
    }

    private StreamDecision handlePythonError(ActiveNagagiSession session, JsonNode data) {
        String code = extractOptionalText(data, "code");
        if (code == null) {
            code = "PYTHON_ERROR";
        }
        String message = extractOptionalText(data, "message");
        if (message == null) {
            message = "Python 출구 번호판 OCR 분석 중 오류가 발생했습니다.";
        }
        emitErrorAndFinalizeFailed(session, code, message);
        return StreamDecision.HANDLED_FAILURE;
    }

    private void emitErrorAndFinalizeFailed(ActiveNagagiSession session, String code, String message) {
        long errSeq = session.appendEvent("error", new ErrorEventData(code, message));
        persistenceService.updateSessionState(
                session.sessionId, null, null, errSeq, code, message, true, false, null);
        finalizeTerminalSession(session, NagagiSessionEntity.STATUS_FAILED, code, message);
    }

    private void finalizeTerminalSession(
            ActiveNagagiSession session,
            String finalStatus,
            String errorCode,
            String errorMessage) {
        int finalProgress;
        long completedSeq;
        String mediaUrl;
        synchronized (session.stateLock) {
            if (session.terminalFinalized) {
                return;
            }
            session.terminalFinalized = true;
            session.status = finalStatus;
            session.errorCode = errorCode;
            session.errorMessage = errorMessage;
            if (NagagiSessionEntity.STATUS_COMPLETED.equals(finalStatus)) {
                session.progress = 100;
            }
            finalProgress = session.progress;
            session.finishedInstant = Instant.now();
            mediaUrl = hasReadableFile(session.mediaFile) ? buildMediaUrl(session.sessionId) : null;
            completedSeq = session.appendEvent(
                    "completed",
                    new CompletedEventData(finalStatus, finalProgress, mediaUrl, errorCode, errorMessage));
        }

        LocalDateTime refreshedMediaExpiry = persistenceService.nowSeoul().plus(mediaRetention);
        persistenceService.updateSessionState(
                session.sessionId,
                finalStatus,
                finalProgress,
                completedSeq,
                errorCode,
                errorMessage,
                errorCode != null || errorMessage != null,
                true,
                refreshedMediaExpiry);
        session.markStreamDone();
    }

    // --- Event Streaming Helpers ---

    private void streamInMemoryEvents(
            ActiveNagagiSession session,
            long afterSeq,
            HttpServletResponse response) {
        long cursor = afterSeq;
        while (!shuttingDown.get()) {
            List<StreamEventEnvelope> batch = new ArrayList<>();
            boolean done;
            synchronized (session.eventLogLock) {
                for (StreamEventEnvelope env : session.eventLog) {
                    if (env.seq() > cursor) {
                        batch.add(env);
                    }
                }
                if (batch.isEmpty()) {
                    if (session.streamDone) {
                        return;
                    }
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
                // 구독 연결 종료는 분석을 중단하지 않는다.
                return;
            }

            if (done) {
                return;
            }
        }
    }

    private void streamPersistedTerminalReplay(
            NagagiSessionEntity entity,
            long afterSeq,
            HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-ndjson;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");

        try {
            response.flushBuffer();
            List<DetectionItem> detections = persistenceService.loadDetectionItems(entity.getSessionId());
            long seq = 0L;
            OutputStream out = response.getOutputStream();

            seq++;
            if (seq > afterSeq) {
                writeNdjsonLine(out, StreamEventEnvelope.of(
                        entity.getSessionId(),
                        seq,
                        "started",
                        new StartedEventData(
                                NagagiSessionEntity.STATUS_ACCEPTED,
                                entity.getBranchId(),
                                resolveMediaUrl(entity, null))));
            }
            for (DetectionItem item : detections) {
                seq++;
                if (seq > afterSeq) {
                    writeNdjsonLine(out, StreamEventEnvelope.of(
                            entity.getSessionId(), seq, "detection_updated", item));
                }
            }
            if (NagagiSessionEntity.STATUS_FAILED.equals(entity.getAnalysisStatus())
                    && entity.getErrorCode() != null) {
                seq++;
                if (seq > afterSeq) {
                    writeNdjsonLine(out, StreamEventEnvelope.of(
                            entity.getSessionId(),
                            seq,
                            "error",
                            new ErrorEventData(entity.getErrorCode(), entity.getErrorMessage())));
                }
            }
            long finalSeq = Math.max(seq + 1L, entity.getLastSeq());
            if (finalSeq > afterSeq) {
                writeNdjsonLine(out, StreamEventEnvelope.of(
                        entity.getSessionId(),
                        finalSeq,
                        "completed",
                        new CompletedEventData(
                                entity.getAnalysisStatus(),
                                entity.getProgress(),
                                resolveMediaUrl(entity, null),
                                entity.getErrorCode(),
                                entity.getErrorMessage())));
            }
            out.flush();
            response.flushBuffer();
        } catch (IOException ignored) {
        }
    }

    private void writeNdjsonLine(OutputStream out, StreamEventEnvelope env) throws IOException {
        out.write(eventWriter.writeValueAsBytes(env));
        out.write('\n');
    }

    private SessionDetailResponse buildSessionDetail(NagagiSessionEntity entity) {
        ActiveNagagiSession active = activeSessions.get(entity.getSessionId());
        String status = active != null ? active.getStatus() : entity.getAnalysisStatus();
        int progress = active != null ? active.getProgress() : entity.getProgress();
        long lastSeq = active != null ? Math.max(active.getLastSeq(), entity.getLastSeq()) : entity.getLastSeq();
        String mediaUrl = resolveMediaUrl(entity, active);
        List<DetectionItem> detections = persistenceService.loadDetectionItems(entity.getSessionId());
        return new SessionDetailResponse(
                entity.getSessionId(),
                status,
                progress,
                lastSeq,
                mediaUrl,
                detections);
    }

    private String resolveMediaUrl(NagagiSessionEntity entity, ActiveNagagiSession active) {
        if (active != null) {
            synchronized (active.stateLock) {
                return hasReadableFile(active.mediaFile) ? buildMediaUrl(entity.getSessionId()) : null;
            }
        }
        return hasReadableFile(entity.getMediaPath()) ? buildMediaUrl(entity.getSessionId()) : null;
    }

    private static String buildMediaUrl(String sessionId) {
        return BASE_PATH + "/sessions/" + sessionId + "/media";
    }

    // --- Cleanup & Retention ---

    private void cleanupExpiredResourcesSafe() {
        try {
            synchronized (capacityLock) {
                cleanupExpiredMediaAndMemoryLocked();
            }
        } catch (Throwable ignored) {
        }
    }

    private void cleanupExpiredMediaAndMemoryLocked() {
        // 1) 보관 기간이 지난 업로드 영상 파일 정리 (완료 세션 결과·요금 스냅샷은 유지)
        List<NagagiSessionEntity> expiredMedia = persistenceService.findSessionsWithExpiredMedia();
        if (expiredMedia != null) {
            for (NagagiSessionEntity entity : expiredMedia) {
                ActiveNagagiSession active = activeSessions.get(entity.getSessionId());
                if (active != null && (active.workerRunning.get() || active.activeMediaReaders.get() > 0)) {
                    continue;
                }
                deleteMediaFileOnly(entity, active);
            }
        }

        // 2) 전체 세션 보관 기간 만료 시 EXPIRED로 상태 전환 (요금 스냅샷/주차 기록은 보존)
        LocalDateTime sessionCutoff = persistenceService.nowSeoul().minus(sessionRetention);
        List<NagagiSessionEntity> expiredSessions = persistenceService.findSessionsEligibleForExpiration(sessionCutoff);
        if (expiredSessions != null) {
            for (NagagiSessionEntity entity : expiredSessions) {
                ActiveNagagiSession active = activeSessions.get(entity.getSessionId());
                if (active != null && (active.workerRunning.get()
                        || active.activeSubscribers.get() > 0
                        || active.activeMediaReaders.get() > 0)) {
                    continue;
                }
                if (entity.getMediaPath() != null) {
                    long freed = NagagiMediaStorageService.deleteAndMeasureFreedBytes(Path.of(entity.getMediaPath()));
                    if (freed > 0L) {
                        trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - freed));
                    }
                }
                if (active != null) {
                    activeSessions.remove(entity.getSessionId(), active);
                }
                persistenceService.markSessionExpired(entity.getSessionId());
            }
        }

        // 3) 오래된 종료 세션의 메모리 캐시만 제거 (DB 조회는 계속 가능)
        Instant now = Instant.now();
        for (ActiveNagagiSession session : List.copyOf(activeSessions.values())) {
            boolean evictable;
            synchronized (session.stateLock) {
                evictable = !session.workerRunning.get()
                        && session.isTerminal()
                        && session.finishedInstant != null
                        && Duration.between(session.finishedInstant, now).compareTo(inMemorySessionTtl) >= 0
                        && session.activeSubscribers.get() == 0
                        && session.activeMediaReaders.get() == 0;
            }
            if (evictable) {
                activeSessions.remove(session.sessionId, session);
            }
        }
    }

    private void evictOldestFinishedMemorySessionsLocked(int count, String protectedSessionId) {
        if (count <= 0) {
            return;
        }
        List<ActiveNagagiSession> candidates = new ArrayList<>();
        for (ActiveNagagiSession s : activeSessions.values()) {
            if (s.sessionId.equals(protectedSessionId)) {
                continue;
            }
            synchronized (s.stateLock) {
                if (!s.workerRunning.get()
                        && s.isTerminal()
                        && s.activeSubscribers.get() == 0
                        && s.activeMediaReaders.get() == 0) {
                    candidates.add(s);
                }
            }
        }
        candidates.sort(Comparator.comparing(s -> s.finishedInstant == null ? Instant.EPOCH : s.finishedInstant));
        int evicted = 0;
        for (ActiveNagagiSession c : candidates) {
            if (evicted >= count) {
                break;
            }
            activeSessions.remove(c.sessionId, c);
            evicted++;
        }
    }

    private void reclaimMediaDiskSpaceLocked(long targetBytes, String protectedSessionId) {
        List<NagagiSessionEntity> candidates = persistenceService.findFinishedSessionsWithMediaOldestFirst();
        if (candidates == null) {
            return;
        }
        for (NagagiSessionEntity entity : candidates) {
            if (trackedDiskBytes.get() <= targetBytes) {
                break;
            }
            if (entity.getSessionId().equals(protectedSessionId)) {
                continue;
            }
            ActiveNagagiSession active = activeSessions.get(entity.getSessionId());
            if (active != null && (active.workerRunning.get() || active.activeMediaReaders.get() > 0)) {
                continue;
            }
            deleteMediaFileOnly(entity, active);
        }
    }

    private void deleteMediaFileOnly(NagagiSessionEntity entity, ActiveNagagiSession active) {
        if (entity.getMediaPath() != null) {
            long freed = NagagiMediaStorageService.deleteAndMeasureFreedBytes(Path.of(entity.getMediaPath()));
            if (freed > 0L) {
                trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - freed));
            }
        }
        if (active != null) {
            synchronized (active.stateLock) {
                active.mediaFile = null;
            }
        }
        persistenceService.clearMediaPath(entity.getSessionId());
    }

    private boolean tryAcquireActiveSlot() {
        while (true) {
            int current = activeSessionCount.get();
            if (current >= maxActiveSessions) {
                return false;
            }
            if (activeSessionCount.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private void releaseActiveSlotOnce(ActiveNagagiSession session) {
        if (session.slotReleased.compareAndSet(false, true)) {
            activeSessionCount.decrementAndGet();
        }
    }

    // --- Parsing Helpers ---

    private static int parseProgress(JsonNode data) {
        if (data == null) {
            return 0;
        }
        JsonNode p = data.path("progress");
        if (p.isMissingNode() || p.isNull()) {
            p = data.path("percent");
        }
        if (p.isNumber() && Double.isFinite(p.asDouble())) {
            double v = p.asDouble();
            if (v > 0.0 && v <= 1.0 && !p.isIntegralNumber()) {
                return (int) Math.round(v * 100.0);
            }
            return (int) Math.max(0L, Math.min(100L, Math.round(v)));
        }
        return 0;
    }

    private static String extractOptionalText(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asString("").trim();
        return text.isEmpty() ? null : text;
    }

    private static Long parseOptionalNonNegativeLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            long val = node.asLong();
            return val >= 0L ? val : null;
        }
        if (node.isNumber()) {
            double val = node.asDouble();
            if (Double.isFinite(val) && val >= 0.0) {
                return Math.round(val);
            }
        }
        return null;
    }

    private static Double parseOptionalDouble(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
            return null;
        }
        double val = node.asDouble();
        return Double.isFinite(val) ? val : null;
    }

    private static boolean hasReadableFile(String pathStr) {
        return pathStr != null && !pathStr.isBlank() && hasReadableFile(Path.of(pathStr));
    }

    private static boolean hasReadableFile(Path path) {
        return path != null && Files.isRegularFile(path) && Files.isReadable(path);
    }

    private static MediaType parseMediaType(String raw) {
        if (raw == null || raw.isBlank()) {
            return MediaType.parseMediaType("video/mp4");
        }
        try {
            return MediaType.parseMediaType(raw);
        } catch (IllegalArgumentException e) {
            return MediaType.parseMediaType("video/mp4");
        }
    }

    private static String safeFilename(String original, String fallback) {
        if (original == null || original.isBlank()) {
            return fallback;
        }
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

    private static final class ActiveNagagiSession {
        final String sessionId;
        final Long adminId;
        final Long branchId;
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

        volatile Future<?> workerFuture;
        StreamHandle activeStreamHandle;
        Path mediaFile;

        String status = NagagiSessionEntity.STATUS_ACCEPTED;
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
                Path mediaFile,
                String mediaFilename,
                MediaType mediaType,
                int maxEventsPerSession) {
            this.sessionId = sessionId;
            this.adminId = adminId;
            this.branchId = branchId;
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

        int getProgress() {
            synchronized (stateLock) {
                return progress;
            }
        }

        boolean isTerminal() {
            return NagagiSessionEntity.STATUS_COMPLETED.equals(status)
                    || NagagiSessionEntity.STATUS_FAILED.equals(status)
                    || NagagiSessionEntity.STATUS_CANCELED.equals(status)
                    || NagagiSessionEntity.STATUS_EXPIRED.equals(status);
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
                if (current >= maxSubscribers) {
                    return false;
                }
                if (activeSubscribers.compareAndSet(current, current + 1)) {
                    return true;
                }
            }
        }

        boolean activateStreamHandle(StreamHandle handle) {
            synchronized (stateLock) {
                if (canceled.get() || isTerminal()) {
                    return false;
                }
                this.activeStreamHandle = handle;
                return true;
            }
        }

        void clearStreamHandle(StreamHandle handle) {
            synchronized (stateLock) {
                if (this.activeStreamHandle == handle) {
                    this.activeStreamHandle = null;
                }
            }
        }

        void abortActiveStreamHandle() {
            StreamHandle handle;
            synchronized (stateLock) {
                handle = this.activeStreamHandle;
                this.activeStreamHandle = null;
            }
            if (handle != null) {
                handle.abort();
            }
        }
    }
}
