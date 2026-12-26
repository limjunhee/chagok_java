package com.example.chagok.admin.service;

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
import java.util.Locale;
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
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportAcceptedResponse;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportStatusResponse;
import com.example.chagok.admin.model.entity.WookAnalysisVideoExportEntity;
import com.example.chagok.admin.service.WookAnalysisVideoExportService.ExportSourceRequest;
import com.example.chagok.admin.model.dto.WookExitDtos.ApplyLogItem;
import com.example.chagok.admin.model.dto.WookExitDtos.CompleteEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.ErrorEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContext;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContextSeat;
import com.example.chagok.admin.model.dto.WookExitDtos.ReactEventEnvelope;
import com.example.chagok.admin.model.dto.WookExitDtos.SeatStateSaveFailedEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.SeatStateSavedEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.SeatUndoSavedEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionErrorInfo;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionProgressInfo;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoRequest;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.VehicleAnalysisResult;
import com.example.chagok.admin.model.entity.WookExitApplyLogEntity;
import com.example.chagok.admin.model.entity.WookExitSessionEntity;
import com.example.chagok.admin.service.WookExitPersistenceService.ApplyDepartureCommand;
import com.example.chagok.admin.service.WookExitPersistenceService.ApplyDepartureOutcome;
import com.example.chagok.admin.service.WookExitPersistenceService.AuthorizedAdminBranch;
import com.example.chagok.admin.service.WookExitPersistenceService.AuthorizedExitZoneSnapshot;
import com.example.chagok.admin.service.WookExitPersistenceService.SessionMilestoneUpdate;
import com.example.chagok.admin.service.WookExitPersistenceService.UndoExecutionResult;
import com.example.chagok.admin.service.WookExitPythonClient.OutcomeStatus;
import com.example.chagok.admin.service.WookExitPythonClient.PythonExitEvent;
import com.example.chagok.admin.service.WookExitPythonClient.StreamDecision;
import com.example.chagok.admin.service.WookExitPythonClient.StreamHandle;
import com.example.chagok.admin.service.WookExitPythonClient.StreamOutcome;
import com.example.chagok.admin.service.WookExitStorageService.FinalizedTimeline;
import com.example.chagok.admin.service.WookExitStorageService.StoredFile;
import com.example.chagok.admin.service.WookExitStorageService.TimelineLimitExceededException;
import com.example.chagok.admin.service.WookExitStorageService.TimelineWriter;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class WookExitService {

    public static final String BASE_PATH = "/api/admin/wook-exit/v1";
    public static final String CODE_INITIAL_STATE_MISMATCH = "INITIAL_STATE_MISMATCH";
    public static final String MSG_INITIAL_STATE_MISMATCH = "출차영상을 확인해주세요";

    private static final long SUBSCRIBER_WAIT_MS = 5_000L;
    private static final TypeReference<List<VehicleAnalysisResult>> VEHICLE_LIST_TYPE = new TypeReference<>() {
    };

    private final WookExitPersistenceService persistenceService;
    private final WookExitPythonClient pythonClient;
    private final WookExitStorageService storageService;
    private final ObjectProvider<WookAnalysisVideoExportService> exportServiceProvider;
    private final JsonMapper jsonMapper;
    private final ObjectWriter eventWriter;

    private final int maxActiveSessions;
    private final int maxInMemorySessions;
    private final int maxEventsPerSession;
    private final int maxSeenSeqsPerSession;
    private final int maxSubscribersPerSession;
    private final Duration mediaRetention;
    private final Duration inMemorySessionTtl;

    private final ExecutorService sessionExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, ActiveExitSession> activeSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> activeExportReaders = new ConcurrentHashMap<>();
    private final Object capacityLock = new Object();
    private final AtomicInteger activeSessionCount = new AtomicInteger(0);
    private final AtomicLong trackedDiskBytes = new AtomicLong(0L);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookExitService(
            WookExitPersistenceService persistenceService,
            WookExitPythonClient pythonClient,
            WookExitStorageService storageService,
            ObjectProvider<WookAnalysisVideoExportService> exportServiceProvider,
            JsonMapper jsonMapper,
            @Value("${app.wook-exit.max-active-sessions:4}") int maxActiveSessions,
            @Value("${app.wook-exit.max-in-memory-sessions:50}") int maxInMemorySessions,
            @Value("${app.wook-exit.max-events-per-session:20000}") int maxEventsPerSession,
            @Value("${app.wook-exit.max-seen-seqs-per-session:40000}") int maxSeenSeqsPerSession,
            @Value("${app.wook-exit.max-subscribers-per-session:8}") int maxSubscribersPerSession,
            @Value("${app.wook-exit.media-retention:PT2H}") String mediaRetention,
            @Value("${app.wook-exit.in-memory-session-ttl:PT30M}") String inMemorySessionTtl,
            @Value("${app.wook-exit.cleanup-interval:PT1M}") String cleanupInterval) {
        this.persistenceService = persistenceService;
        this.pythonClient = pythonClient;
        this.storageService = storageService;
        this.exportServiceProvider = exportServiceProvider;
        this.jsonMapper = jsonMapper;
        this.eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        this.maxInMemorySessions = Math.max(this.maxActiveSessions, maxInMemorySessions);
        this.maxEventsPerSession = Math.max(8, maxEventsPerSession);
        this.maxSeenSeqsPerSession = Math.max(this.maxEventsPerSession, maxSeenSeqsPerSession);
        this.maxSubscribersPerSession = Math.max(1, maxSubscribersPerSession);
        this.mediaRetention = Duration.parse(mediaRetention);
        this.inMemorySessionTtl = Duration.parse(inMemorySessionTtl);

        this.sessionExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions, daemonThreadFactory("wook-exit-session-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("wook-exit-cleanup-"));

        long cleanupPeriodMs = Math.max(1_000L, Duration.parse(cleanupInterval).toMillis());
        this.cleanupExecutor.scheduleWithFixedDelay(
                this::cleanupExpiredResourcesSafe,
                cleanupPeriodMs,
                cleanupPeriodMs,
                TimeUnit.MILLISECONDS);
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            Long zoneId,
            MultipartFile file) {
        if (shuttingDown.get()) {
            throw WookExitException.serviceUnavailable("SERVER_SHUTTING_DOWN", "서버가 종료 중입니다.");
        }

        persistenceService.verifyAdmin(loginUser);

        if (file == null || file.isEmpty()) {
            throw WookExitException.badRequest("INVALID_VIDEO_FILE", "출차 분석용 영상 파일이 필요합니다.");
        }

        // 초기 조회(지점/구역/전체 주차면/PARKED+exit_time NULL/번호판/충돌 검사/정규화 polygon) 확정
        AuthorizedExitZoneSnapshot snapshot = persistenceService.loadInitialZoneSnapshot(loginUser, zoneId);
        String exitContextJson = writeJson(snapshot.exitContext());

        synchronized (capacityLock) {
            cleanupExpiredMediaAndMemoryLocked();
            if (activeSessions.size() >= maxInMemorySessions) {
                evictOldestFinishedMemorySessionsLocked(activeSessions.size() - maxInMemorySessions + 1, null);
            }
            long maxDisk = storageService.getMaxStorageDiskBytes();
            if (trackedDiskBytes.get() >= maxDisk) {
                reclaimMediaDiskSpaceLocked(maxDisk - 1L, null);
            }
            if (trackedDiskBytes.get() >= maxDisk) {
                throw WookExitException.insufficientStorage(
                        "STORAGE_LIMIT_EXCEEDED", "출차 분석 미디어·타임라인 디스크 보관 한도에 도달했습니다.");
            }
            if (!tryAcquireActiveSlot()) {
                throw WookExitException.tooManyRequests(
                        "CONCURRENCY_LIMIT_EXCEEDED", "동시 출차 분석 작업 한도를 초과했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        String sessionId = UUID.randomUUID().toString();
        StoredFile storedMedia = null;
        boolean mediaReserved = false;
        TimelineWriter timelineWriter = null;
        ActiveExitSession session = null;
        boolean submitted = false;
        try {
            storedMedia = storageService.saveExitMediaFile(sessionId, file);

            synchronized (capacityLock) {
                long maxDisk = storageService.getMaxStorageDiskBytes();
                long targetBeforeAdd = maxDisk - storedMedia.sizeBytes();
                if (trackedDiskBytes.get() > targetBeforeAdd) {
                    reclaimMediaDiskSpaceLocked(targetBeforeAdd, sessionId);
                }
                if (trackedDiskBytes.get() + storedMedia.sizeBytes() > maxDisk) {
                    throw WookExitException.insufficientStorage(
                            "STORAGE_LIMIT_EXCEEDED", "출차 분석 디스크 보관 한도를 초과했습니다.");
                }
                trackedDiskBytes.addAndGet(storedMedia.sizeBytes());
                mediaReserved = true;
            }

            timelineWriter = storageService.openTimelineWriter(sessionId);

            String mediaFilename = safeFilename(file.getOriginalFilename(), "exit.mp4");
            MediaType mediaType = MediaTypeFactory.getMediaType(mediaFilename)
                    .orElse(MediaType.parseMediaType("video/mp4"));

            LocalDateTime initialExpiresAt = persistenceService.nowSeoul().plus(mediaRetention);
            persistenceService.createSessionRecord(
                    sessionId,
                    snapshot,
                    exitContextJson,
                    storedMedia.path().toAbsolutePath().toString(),
                    mediaType.toString(),
                    storedMedia.sizeBytes(),
                    initialExpiresAt);

            session = new ActiveExitSession(
                    sessionId,
                    snapshot,
                    exitContextJson,
                    storedMedia.path(),
                    storedMedia.sizeBytes(),
                    mediaFilename,
                    mediaType,
                    timelineWriter,
                    maxEventsPerSession);

            activeSessions.put(sessionId, session);
            ActiveExitSession taskSession = session;
            session.workerFuture = sessionExecutor.submit(() -> runSession(taskSession));
            submitted = true;

            return new SessionAcceptedResponse(sessionId, WookExitSessionEntity.STATUS_VALIDATING);
        } catch (WookExitException e) {
            throw e;
        } catch (IOException e) {
            throw new WookExitException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "MEDIA_STORAGE_ERROR",
                    "업로드 영상을 보관하지 못했습니다.");
        } finally {
            if (!submitted) {
                if (session != null) {
                    activeSessions.remove(session.sessionId, session);
                    releaseActiveSlotOnce(session);
                    session.timelineWriter.closeAndCleanupStaging();
                    session.workerRunning.set(false);
                } else {
                    activeSessionCount.decrementAndGet();
                    if (timelineWriter != null) {
                        timelineWriter.closeAndCleanupStaging();
                    }
                }
                if (storedMedia != null) {
                    WookExitStorageService.deleteQuietly(storedMedia.path());
                    if (mediaReserved) {
                        trackedDiskBytes.addAndGet(-storedMedia.sizeBytes());
                    }
                }
            }
        }
    }

    public Optional<SessionStatusResponse> getLatestSession(LoginUser loginUser, Long branchId) {
        AuthorizedAdminBranch auth = persistenceService.resolveAuthorizedAdmin(loginUser, branchId);
        Optional<WookExitSessionEntity> latestEntity = persistenceService.findLatestSessionEntity(
                auth.adminId(), auth.branchId());
        if (latestEntity.isEmpty()) {
            return Optional.empty();
        }
        WookExitSessionEntity entity = latestEntity.get();
        return Optional.of(buildSessionStatusResponse(entity, activeSessions.get(entity.getSessionId())));
    }

    public SessionStatusResponse getSessionStatus(LoginUser loginUser, String sessionId) {
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        return buildSessionStatusResponse(entity, activeSessions.get(sessionId));
    }

    public void streamEvents(
            LoginUser loginUser,
            String sessionId,
            long afterSeq,
            HttpServletResponse response) {
        if (afterSeq < 0) {
            throw WookExitException.badRequest("INVALID_AFTER_SEQ", "after_seq는 0 이상이어야 합니다.");
        }
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        ActiveExitSession session = activeSessions.get(sessionId);

        if (session == null) {
            // 메모리에서 만료된 종료 세션도 재연결 시 최종 완료 상태 이벤트를 안전하게 전달
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/x-ndjson;charset=UTF-8");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
            response.setHeader("X-Accel-Buffering", "no");
            try {
                response.flushBuffer();
                long finalSeq = Math.max(1L, entity.getLastEventSeq());
                if (afterSeq < finalSeq) {
                    List<ApplyLogItem> logs = persistenceService.loadApplyLogsWithUndoStatus(entity, false);
                    int applied = (int) logs.stream()
                            .filter(l -> !WookExitApplyLogEntity.STATUS_FAILED.equals(l.applyStatus()))
                            .count();
                    int failed = (int) logs.stream()
                            .filter(l -> WookExitApplyLogEntity.STATUS_FAILED.equals(l.applyStatus()))
                            .count();
                    String mediaUrl = hasReadableFile(entity.getMediaPath())
                            ? BASE_PATH + "/sessions/" + sessionId + "/media"
                            : null;
                    String timelineUrl = hasReadableFile(entity.getTimelinePath())
                            ? BASE_PATH + "/sessions/" + sessionId + "/timeline"
                            : null;
                    ReactEventEnvelope env = new ReactEventEnvelope(
                            sessionId,
                            finalSeq,
                            "complete",
                            entity.getDurationMs(),
                            new CompleteEventData(
                                    entity.getStatus(),
                                    entity.getProcessedFrames(),
                                    entity.getProcessedUntilMs(),
                                    entity.getDurationMs(),
                                    applied,
                                    failed,
                                    mediaUrl,
                                    timelineUrl,
                                    entity.getErrorCode(),
                                    entity.getErrorMessage()));
                    OutputStream out = response.getOutputStream();
                    out.write(eventWriter.writeValueAsBytes(env));
                    out.write('\n');
                    out.flush();
                    response.flushBuffer();
                }
            } catch (IOException ignored) {
            }
            return;
        }

        if (!session.tryAcquireSubscriber(maxSubscribersPerSession)) {
            throw WookExitException.tooManyRequests(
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
                // GET 연결 종료로 분석을 취소하지 않는다.
                return;
            }
            streamInMemorySessionEvents(session, afterSeq, response);
        } finally {
            session.activeSubscribers.decrementAndGet();
        }
    }

    public void streamMedia(
            LoginUser loginUser,
            String sessionId,
            String rangeHeader,
            boolean headOnly,
            HttpServletRequest request,
            HttpServletResponse response) {
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        ActiveExitSession active = activeSessions.get(sessionId);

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
            storageService.streamMedia(
                    mediaFile, mediaType, rangeHeader, headOnly, sessionId, request, response);
        } finally {
            if (active != null) {
                active.activeMediaReaders.decrementAndGet();
            }
        }
    }

    public void streamTimeline(
            LoginUser loginUser,
            String sessionId,
            HttpServletResponse response) {
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        ActiveExitSession active = activeSessions.get(sessionId);

        Path timelineFile;
        if (active != null) {
            synchronized (active.stateLock) {
                if (!active.timelineReady || active.timelineFile == null) {
                    throw WookExitException.conflict(
                            "EXIT_TIMELINE_NOT_READY", "타임라인이 아직 준비되지 않았습니다.");
                }
                timelineFile = active.timelineFile;
            }
            active.activeTimelineReaders.incrementAndGet();
        } else {
            if (!entity.isTerminal() || entity.getTimelinePath() == null) {
                throw WookExitException.conflict(
                        "EXIT_TIMELINE_NOT_READY", "타임라인이 아직 준비되지 않았거나 보관 기간이 만료되었습니다.");
            }
            timelineFile = Path.of(entity.getTimelinePath());
        }

        try {
            storageService.streamTimelineJson(timelineFile, response);
        } finally {
            if (active != null) {
                active.activeTimelineReaders.decrementAndGet();
            }
        }
    }

    public ExportAcceptedResponse createExport(LoginUser loginUser, String sessionId) {
        WookAnalysisVideoExportService exportService = requireExportService();
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);

        Path mediaFile;
        String mediaFilename;
        MediaType mediaType;
        Path timelineFile;
        ActiveExitSession leasedActive;

        synchronized (capacityLock) {
            ActiveExitSession active = activeSessions.get(sessionId);
            if (active != null && active.workerRunning.get()) {
                throw WookExitException.conflict(
                        "SESSION_NOT_COMPLETED",
                        "전체 분석이 완료(COMPLETED)된 세션에서만 분석 영상을 생성할 수 있습니다.");
            }
            if (!WookExitSessionEntity.STATUS_COMPLETED.equals(entity.getStatus())) {
                throw WookExitException.conflict(
                        "SESSION_NOT_COMPLETED",
                        "전체 분석이 완료(COMPLETED)된 세션에서만 분석 영상을 생성할 수 있습니다.");
            }

            if (active != null) {
                synchronized (active.stateLock) {
                    if (!active.timelineReady || active.mediaFile == null || active.timelineFile == null) {
                        throw WookExitException.conflict(
                                "EXPORT_SOURCE_NOT_READY",
                                "분석 영상 생성에 필요한 원본 영상 또는 확정된 타임라인을 사용할 수 없습니다.");
                    }
                    mediaFile = active.mediaFile;
                    mediaFilename = active.mediaFilename;
                    mediaType = active.mediaType;
                    timelineFile = active.timelineFile;
                }
            } else {
                mediaFile = entity.getMediaPath() == null ? null : Path.of(entity.getMediaPath());
                timelineFile = entity.getTimelinePath() == null ? null : Path.of(entity.getTimelinePath());
                mediaFilename = (mediaFile == null || mediaFile.getFileName() == null)
                        ? "exit.mp4"
                        : safeFilename(mediaFile.getFileName().toString(), "exit.mp4");
                mediaType = parseMediaType(entity.getMediaContentType());
            }

            if (!hasReadableFile(mediaFile) || !hasReadableFile(timelineFile)) {
                throw WookExitException.conflict(
                        "EXPORT_SOURCE_NOT_READY",
                        "분석 영상 생성에 필요한 원본 영상 또는 확정된 타임라인이 만료되었습니다.");
            }

            leasedActive = active;
            acquireExportReader(sessionId);
            if (leasedActive != null) {
                leasedActive.activeMediaReaders.incrementAndGet();
                leasedActive.activeTimelineReaders.incrementAndGet();
            }
        }

        AtomicBoolean released = new AtomicBoolean(false);
        Runnable releaseLease = () -> {
            if (released.compareAndSet(false, true)) {
                releaseExportReader(sessionId);
                if (leasedActive != null) {
                    leasedActive.activeMediaReaders.decrementAndGet();
                    leasedActive.activeTimelineReaders.decrementAndGet();
                }
            }
        };

        return exportService.createOrReuseExport(new ExportSourceRequest(
                WookAnalysisVideoExportEntity.TYPE_EXIT,
                entity.getSessionId(),
                entity.getAdminId(),
                entity.getBranchId(),
                mediaFile,
                mediaFilename,
                mediaType,
                timelineFile,
                releaseLease));
    }

    public ExportStatusResponse getExportStatus(LoginUser loginUser, String sessionId, String exportId) {
        WookAnalysisVideoExportService exportService = requireExportService();
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        return exportService.getExportStatus(
                WookAnalysisVideoExportEntity.TYPE_EXIT,
                sessionId,
                exportId,
                BASE_PATH,
                entity.getAdminId(),
                entity.getBranchId());
    }

    public void downloadExport(
            LoginUser loginUser,
            String sessionId,
            String exportId,
            HttpServletResponse response) {
        WookAnalysisVideoExportService exportService = requireExportService();
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        exportService.downloadExport(
                WookAnalysisVideoExportEntity.TYPE_EXIT,
                sessionId,
                exportId,
                entity.getAdminId(),
                entity.getBranchId(),
                response);
    }

    private WookAnalysisVideoExportService requireExportService() {
        WookAnalysisVideoExportService exportService = exportServiceProvider.getIfAvailable();
        if (exportService == null) {
            throw WookExitException.serviceUnavailable(
                    "EXPORT_SERVICE_UNAVAILABLE", "분석 영상 생성 서비스가 활성화되어 있지 않습니다.");
        }
        return exportService;
    }

    private void acquireExportReader(String sessionId) {
        activeExportReaders.computeIfAbsent(sessionId, ignored -> new AtomicInteger(0)).incrementAndGet();
    }

    private void releaseExportReader(String sessionId) {
        AtomicInteger counter = activeExportReaders.get(sessionId);
        if (counter != null && counter.decrementAndGet() <= 0) {
            activeExportReaders.remove(sessionId, counter);
        }
    }

    private boolean hasActiveExportReaders(String sessionId) {
        AtomicInteger counter = activeExportReaders.get(sessionId);
        return counter != null && counter.get() > 0;
    }

    public UndoResponse undoEvent(
            LoginUser loginUser,
            String sessionId,
            String eventId,
            UndoRequest request) {
        ActiveExitSession active = activeSessions.get(sessionId);
        boolean workerStillRunning = active != null && active.workerRunning.get();

        UndoExecutionResult result = persistenceService.undoAppliedEvent(
                loginUser, sessionId, eventId, request, workerStillRunning);

        if (result.newlyUndone() && active != null) {
            UndoResponse undoResp = result.response();
            synchronized (active.stateLock) {
                VehicleTrackState vs = active.findVehicleByRecordId(undoResp.restoredState().parkingRecordId());
                if (vs != null) {
                    vs.applyStatus = undoResp.applyStatus();
                    vs.applyVersion = undoResp.version();
                }
                active.appendEvent(
                        "seat_undo_saved",
                        null,
                        new SeatUndoSavedEventData(
                                undoResp.eventId(),
                                undoResp.version(),
                                undoResp.applyStatus(),
                                undoResp.undoneAt(),
                                undoResp.restoredState()));
            }
            // DB 세션 차량 요약 스냅샷도 최신 apply_status로 갱신 (원본 타임라인 파일은 절대 불변)
            persistenceService.updateSessionMilestone(new SessionMilestoneUpdate(
                    sessionId,
                    null,
                    writeJson(snapshotVehicles(active)),
                    null,
                    null,
                    null,
                    null,
                    active.getLastEventSeq(),
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false));
        }
        return result.response();
    }

    /**
     * 명시적 취소 API.
     * 실행 중인 upstream Python 스트림만 중단하며, 이미 커밋된 DB 변경을 자동 복구하지 않는다.
     */
    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        WookExitSessionEntity entity = requireOwnedSessionEntity(loginUser, sessionId);
        ActiveExitSession active = activeSessions.get(sessionId);

        if (active == null) {
            return new SessionCancelResponse(sessionId, entity.getStatus());
        }

        boolean performedCancel = false;
        String resultingStatus;
        StreamHandle handleToAbort = null;
        synchronized (active.stateLock) {
            if (active.canceled.get()) {
                return new SessionCancelResponse(sessionId, WookExitSessionEntity.STATUS_CANCELED);
            }
            if (active.isTerminal()) {
                return new SessionCancelResponse(sessionId, active.status);
            }
            active.canceled.set(true);
            active.status = WookExitSessionEntity.STATUS_CANCELED;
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
                finalizeCanceledOrFailedSession(active);
                active.timelineWriter.closeAndCleanupStaging();
                active.workerRunning.set(false);
                releaseActiveSlotOnce(active);
                emitCompleteIfNeededAndCloseStream(active);
            }
        }
        return new SessionCancelResponse(sessionId, resultingStatus);
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        cleanupExecutor.shutdownNow();
        for (ActiveExitSession session : activeSessions.values()) {
            session.canceled.set(true);
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            session.markStreamDone();
            session.timelineWriter.closeAndCleanupStaging();
        }
        activeSessions.clear();
        sessionExecutor.shutdownNow();
    }

    // --- Background Session Execution ---

    private void runSession(ActiveExitSession session) {
        session.workerStarted.set(true);
        try {
            StreamHandle handle = new StreamHandle();
            if (!session.activateStreamHandle(handle)) {
                finalizeCanceledOrFailedSession(session);
                return;
            }

            StreamOutcome outcome;
            try {
                outcome = pythonClient.streamExitAnalysis(
                        session.sessionId,
                        session.mediaFile,
                        session.mediaFilename,
                        session.mediaType,
                        session.exitContextJson,
                        handle,
                        event -> handlePythonEvent(session, event));
            } finally {
                session.clearStreamHandle(handle);
            }

            if (session.canceled.get() || outcome.status() == OutcomeStatus.CANCELED) {
                finalizeCanceledOrFailedSession(session);
                return;
            }

            if (outcome.status() == OutcomeStatus.FAILED) {
                String code = outcome.errorCode() != null ? outcome.errorCode() : "UPSTREAM_ERROR";
                String message = outcome.errorMessage() != null
                        ? outcome.errorMessage()
                        : "Python 출차 분석에 실패했습니다.";
                recordFatalFailure(session, code, message, true);
                finalizeCanceledOrFailedSession(session);
                return;
            }

            if (outcome.status() == OutcomeStatus.HANDLED_FAILURE) {
                finalizeCanceledOrFailedSession(session);
                return;
            }

            // source_complete 도착 및 모든 선행 seat_departed DB 트랜잭션 확정 이후 최종 검증
            boolean initialValidated;
            int failedApplyCount;
            synchronized (session.stateLock) {
                initialValidated = session.initialValidated;
                failedApplyCount = session.failedApplyCount;
            }

            if (!initialValidated) {
                recordFatalFailure(
                        session,
                        "INITIAL_VALIDATION_MISSING",
                        "초기 상태 검증(initial_validated) 없이 분석이 종료되었습니다.",
                        true);
                finalizeCanceledOrFailedSession(session);
                return;
            }

            if (failedApplyCount > 0) {
                recordFatalFailure(
                        session,
                        "PARTIAL_DB_APPLY_FAILED",
                        "일부 주차면 이탈 DB 반영에 실패했습니다(" + failedApplyCount + "건). 처리 로그를 확인해 주세요.",
                        false);
                finalizeCanceledOrFailedSession(session);
                return;
            }

            // 정상 분석 완료 -> 불변 timeline.json 원자적 게시 후 COMPLETED 전환
            finalizeCompletedSession(session);
        } catch (Throwable unexpected) {
            if (!session.canceled.get()) {
                log.error("출차 분석 세션 처리 중 예기치 못한 오류: sessionId={}", session.sessionId, unexpected);
                String msg = (unexpected.getMessage() == null || unexpected.getMessage().isBlank())
                        ? "출차 분석 처리 중 내부 오류가 발생했습니다."
                        : unexpected.getMessage();
                recordFatalFailure(session, "INTERNAL_ERROR", msg, true);
            }
            finalizeCanceledOrFailedSession(session);
        } finally {
            session.abortActiveStreamHandle();
            session.timelineWriter.closeAndCleanupStaging();
            session.workerRunning.set(false);
            releaseActiveSlotOnce(session);
            // 워커 종료와 DB 마일스톤 저장이 모두 확정된 뒤 terminal complete 이벤트를 게시한다.
            emitCompleteIfNeededAndCloseStream(session);
        }
    }

    private StreamDecision handlePythonEvent(ActiveExitSession session, PythonExitEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (session.seenSeqs.contains(event.seq())) {
                return StreamDecision.CONTINUE;
            }
            if (session.seenSeqs.size() >= maxSeenSeqsPerSession) {
                recordFatalFailureLocked(
                        session,
                        "SEQ_TRACKING_LIMIT_EXCEEDED",
                        "Python 이벤트 시퀀스 추적 한도(" + maxSeenSeqsPerSession + ")를 초과했습니다.",
                        true);
                return StreamDecision.HANDLED_FAILURE;
            }
            session.seenSeqs.add(event.seq());

            if (event.videoTimeMs() != null && event.videoTimeMs() > session.maxObservedVideoTimeMs) {
                session.maxObservedVideoTimeMs = event.videoTimeMs();
            }
        }

        return switch (event.type()) {
            case "initial_validated" -> handleInitialValidated(session, event);
            case "tracking_frame" -> handleTrackingFrame(session, event);
            case "seat_departed" -> handleSeatDeparted(session, event);
            case "track_disappeared" -> handleTrackDisappeared(session, event);
            case "progress" -> handleProgress(session, event);
            case "source_complete" -> handleSourceComplete(session, event);
            case "error" -> handlePythonError(session, event);
            default -> handleAuxiliaryEvent(session, event);
        };
    }

    private StreamDecision handleInitialValidated(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        boolean mismatch = (data.path("matched").isBoolean() && !data.path("matched").asBoolean())
                || (data.path("valid").isBoolean() && !data.path("valid").asBoolean());
        if (mismatch) {
            recordFatalFailure(session, CODE_INITIAL_STATE_MISMATCH, MSG_INITIAL_STATE_MISMATCH, true);
            return StreamDecision.HANDLED_FAILURE;
        }

        long eventSeq;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }
            session.initialValidated = true;
            session.status = WookExitSessionEntity.STATUS_ANALYZING;
            eventSeq = session.appendEvent("initial_validated", event.videoTimeMs(), data);
        }

        try {
            session.timelineWriter.appendEvent(eventSeq, "initial_validated", event.videoTimeMs(), data);
        } catch (TimelineLimitExceededException limit) {
            recordFatalFailure(session, limit.getCode(), limit.getMessage(), true);
            return StreamDecision.HANDLED_FAILURE;
        } catch (IOException ioError) {
            recordFatalFailure(session, "TIMELINE_WRITE_ERROR", "타임라인 기록에 실패했습니다: " + ioError.getMessage(), true);
            return StreamDecision.HANDLED_FAILURE;
        }

        // VALIDATING -> ANALYZING 마일스톤만 DB 반영
        persistenceService.updateSessionMilestone(new SessionMilestoneUpdate(
                session.sessionId,
                WookExitSessionEntity.STATUS_ANALYZING,
                null,
                null,
                null,
                null,
                null,
                eventSeq,
                false,
                null,
                null,
                null,
                null,
                null,
                false));
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleTrackingFrame(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        long ptsMs = resolveFramePtsMs(data, event.videoTimeMs());

        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.initialValidated) {
                recordFatalFailureLocked(
                        session,
                        "INVALID_EVENT",
                        "initial_validated 이전에 tracking_frame을 수신할 수 없습니다.",
                        true);
                return StreamDecision.HANDLED_FAILURE;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }

            if (ptsMs > session.maxObservedVideoTimeMs) {
                session.maxObservedVideoTimeMs = ptsMs;
            }
            JsonNode processedUntilNode = data.path("processed_until_ms");
            if (processedUntilNode.isNumber() && Double.isFinite(processedUntilNode.asDouble())) {
                long processedMs = Math.round(processedUntilNode.asDouble());
                if (processedMs >= 0L) {
                    session.processedUntilMs = session.processedUntilMs == null
                            ? processedMs
                            : Math.max(session.processedUntilMs, processedMs);
                    if (processedMs > session.maxObservedVideoTimeMs) {
                        session.maxObservedVideoTimeMs = processedMs;
                    }
                }
            }

            // tracking_frame은 추적 상태와 타임라인만 기록하며 DB 반영이나 저장 성공 이벤트를 만들지 않는다.
            JsonNode tracksNode = data.path("tracks");
            if (tracksNode.isArray()) {
                for (JsonNode track : tracksNode) {
                    if (!track.isObject()) {
                        continue;
                    }
                    Long recordId = parseOptionalPositiveLong(track.path("parking_record_id"));
                    Long seatId = parseOptionalPositiveLong(track.path("original_seat_id"));
                    VehicleTrackState vs = recordId != null
                            ? session.findVehicleByRecordId(recordId)
                            : (seatId != null ? session.findVehicleBySeatId(seatId) : null);
                    if (vs == null) {
                        continue;
                    }
                    String analysisVehicleId = extractOptionalText(track, "analysis_vehicle_id");
                    if (analysisVehicleId != null) {
                        vs.analysisVehicleId = analysisVehicleId;
                    }
                    String trackId = extractOptionalText(track, "track_id");
                    if (trackId != null) {
                        vs.trackId = trackId;
                    }
                    if (track.path("observed").isBoolean()) {
                        vs.observed = track.path("observed").asBoolean();
                    }
                    String analysisStatus = extractOptionalText(track, "analysis_status");
                    if (analysisStatus != null && !vs.departed) {
                        vs.analysisStatus = analysisStatus.toUpperCase(Locale.ROOT);
                    }
                    JsonNode confidence = track.path("confidence");
                    if (confidence.isObject()) {
                        vs.confidence = confidence;
                    }
                }
            }

            session.processedFrames++;
            session.appendEvent("tracking_frame", event.videoTimeMs(), data);
        }

        // 대량 프레임은 디스크 타임라인에만 기록하며 매 프레임 DB 갱신 금지
        try {
            session.timelineWriter.appendFrame(ptsMs, data);
        } catch (TimelineLimitExceededException limit) {
            recordFatalFailure(session, limit.getCode(), limit.getMessage(), true);
            return StreamDecision.HANDLED_FAILURE;
        } catch (IOException ioError) {
            recordFatalFailure(session, "TIMELINE_WRITE_ERROR", "타임라인 프레임 기록에 실패했습니다: " + ioError.getMessage(), true);
            return StreamDecision.HANDLED_FAILURE;
        }

        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleSeatDeparted(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.initialValidated) {
                recordFatalFailureLocked(
                        session,
                        "INVALID_EVENT",
                        "initial_validated 이전에 seat_departed를 처리할 수 없습니다.",
                        true);
                return StreamDecision.HANDLED_FAILURE;
            }
        }

        String analysisVehicleId = extractOptionalText(data, "analysis_vehicle_id");
        String trackId = extractOptionalText(data, "track_id");
        Long parkingRecordId = parseOptionalPositiveLong(data.path("parking_record_id"));
        Long vehicleId = parseOptionalPositiveLong(data.path("vehicle_id"));
        Long seatId = parseOptionalPositiveLong(data.path("seat_id"));
        Long detectedVideoTimeMs = parseOptionalNonNegativeLong(data.path("detected_video_time_ms"));
        if (detectedVideoTimeMs == null) {
            detectedVideoTimeMs = event.videoTimeMs();
        }
        JsonNode confidenceNode = data.path("confidence").isObject() ? data.path("confidence") : null;
        String confidenceJson = confidenceNode == null ? null : writeJson(confidenceNode);

        String pythonEventId = extractOptionalText(data, "event_id");
        String sourceEventKey = pythonEventId != null
                ? "py:" + pythonEventId
                : "seq:" + event.seq() + ":rec:" + (parkingRecordId == null ? "null" : parkingRecordId);

        // 1) 초기 스냅샷과 record_id / vehicle_id / seat_id 관계 검증 (Python 임의 ID 신뢰 금지)
        ExitContextSeat snapshotSeat = seatId == null ? null : session.parkedSeatsBySeatId.get(seatId);
        boolean snapshotMatched = snapshotSeat != null
                && parkingRecordId != null
                && vehicleId != null
                && parkingRecordId.equals(snapshotSeat.parkingRecordId())
                && vehicleId.equals(snapshotSeat.vehicleId());

        if (!snapshotMatched) {
            String reason = "seat_departed의 record_id/vehicle_id/seat_id가 초기 DB 스냅샷과 일치하지 않아 변경을 거부했습니다.";
            WookExitApplyLogEntity failedLog = safeRecordFailedLog(
                    session, analysisVehicleId, trackId, event.seq(), sourceEventKey,
                    parkingRecordId, vehicleId, null, seatId, null, detectedVideoTimeMs, confidenceJson,
                    "SNAPSHOT_MISMATCH", reason);

            long departedSeq;
            long failedSeq;
            SeatStateSaveFailedEventData failedData = new SeatStateSaveFailedEventData(
                    failedLog == null ? null : failedLog.getEventId(),
                    analysisVehicleId,
                    trackId,
                    parkingRecordId,
                    vehicleId,
                    seatId,
                    "SNAPSHOT_MISMATCH",
                    reason);
            synchronized (session.stateLock) {
                if (!session.canAppendEvents(2)) {
                    recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                    return StreamDecision.HANDLED_FAILURE;
                }
                session.failedApplyCount++;
                departedSeq = session.appendEvent("seat_departed", detectedVideoTimeMs, data);
                failedSeq = session.appendEvent("seat_state_save_failed", detectedVideoTimeMs, failedData);
            }
            appendTimelineEventQuietly(session, departedSeq, "seat_departed", detectedVideoTimeMs, data);
            appendTimelineEventQuietly(session, failedSeq, "seat_state_save_failed", detectedVideoTimeMs, failedData);
            return StreamDecision.CONTINUE;
        }

        // 2) 동일 세션·동일 주차 기록의 중복 이탈 이벤트 선차단 (되돌린 이벤트 재적용 포함)
        synchronized (session.stateLock) {
            if (!session.handledRecordIds.add(parkingRecordId)) {
                return StreamDecision.CONTINUE;
            }
            if (!session.canAppendEvents(2)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }
        }

        long departedSeq;
        synchronized (session.stateLock) {
            departedSeq = session.appendEvent("seat_departed", detectedVideoTimeMs, data);
        }
        appendTimelineEventQuietly(session, departedSeq, "seat_departed", detectedVideoTimeMs, data);

        // 3) 실제 DB 자동 반영 트랜잭션 실행 (트랜잭션 커밋 완료 후에만 seat_state_saved 발행)
        try {
            ApplyDepartureOutcome outcome = persistenceService.applySeatDeparted(new ApplyDepartureCommand(
                    session.sessionId,
                    session.branchId,
                    session.floorId,
                    session.zoneId,
                    analysisVehicleId,
                    trackId,
                    event.seq(),
                    sourceEventKey,
                    snapshotSeat.parkingRecordId(),
                    snapshotSeat.vehicleId(),
                    snapshotSeat.seatId(),
                    detectedVideoTimeMs,
                    confidenceJson));

            if (outcome.duplicate()) {
                return StreamDecision.CONTINUE;
            }

            WookExitApplyLogEntity savedLog = outcome.log();
            SeatStateSavedEventData savedData = new SeatStateSavedEventData(
                    savedLog.getEventId(),
                    savedLog.getVersion(),
                    savedLog.getApplyStatus(),
                    savedLog.getAnalysisVehicleId(),
                    savedLog.getTrackId(),
                    savedLog.getParkingRecordId(),
                    savedLog.getVehicleId(),
                    savedLog.getPlateNumber(),
                    savedLog.getSeatId(),
                    savedLog.getSeatNo(),
                    RecordStatus.EXITING.name(),
                    OccupancyStatus.EMPTY.name(),
                    null,
                    null,
                    savedLog.getDetectedVideoTimeMs(),
                    WookExitPersistenceService.toSeoulOffset(savedLog.getAppliedAt()));

            long savedSeq;
            synchronized (session.stateLock) {
                session.appliedCount++;
                VehicleTrackState vs = session.findVehicleByRecordId(snapshotSeat.parkingRecordId());
                if (vs != null) {
                    if (analysisVehicleId != null) {
                        vs.analysisVehicleId = analysisVehicleId;
                    }
                    if (trackId != null) {
                        vs.trackId = trackId;
                    }
                    vs.departed = true;
                    vs.analysisStatus = RecordStatus.EXITING.name();
                    vs.detectedVideoTimeMs = detectedVideoTimeMs;
                    if (confidenceNode != null) {
                        vs.confidence = confidenceNode;
                    }
                    vs.applyEventId = savedLog.getEventId();
                    vs.applyStatus = savedLog.getApplyStatus();
                    vs.applyVersion = savedLog.getVersion();
                }
                savedSeq = session.appendEvent("seat_state_saved", detectedVideoTimeMs, savedData);
            }
            appendTimelineEventQuietly(session, savedSeq, "seat_state_saved", detectedVideoTimeMs, savedData);
            return StreamDecision.CONTINUE;
        } catch (Throwable applyFailure) {
            String code = (applyFailure instanceof WookExitException we) ? we.getCode() : "DB_APPLY_FAILED";
            String message = (applyFailure.getMessage() == null || applyFailure.getMessage().isBlank())
                    ? "주차면 이탈 DB 반영 중 오류가 발생했습니다."
                    : applyFailure.getMessage();
            log.warn("출차 이탈 자동 DB 반영 실패: sessionId={}, recordId={}, code={}, message={}",
                    session.sessionId, snapshotSeat.parkingRecordId(), code, message);

            WookExitApplyLogEntity failedLog = safeRecordFailedLog(
                    session, analysisVehicleId, trackId, event.seq(), sourceEventKey,
                    snapshotSeat.parkingRecordId(), snapshotSeat.vehicleId(), snapshotSeat.plate(),
                    snapshotSeat.seatId(), snapshotSeat.seatNo(), detectedVideoTimeMs, confidenceJson,
                    code, message);

            SeatStateSaveFailedEventData failedData = new SeatStateSaveFailedEventData(
                    failedLog == null ? null : failedLog.getEventId(),
                    analysisVehicleId,
                    trackId,
                    snapshotSeat.parkingRecordId(),
                    snapshotSeat.vehicleId(),
                    snapshotSeat.seatId(),
                    code,
                    message);

            long failedSeq;
            synchronized (session.stateLock) {
                session.failedApplyCount++;
                VehicleTrackState vs = session.findVehicleByRecordId(snapshotSeat.parkingRecordId());
                if (vs != null) {
                    vs.applyEventId = failedLog == null ? null : failedLog.getEventId();
                    vs.applyStatus = WookExitApplyLogEntity.STATUS_FAILED;
                }
                failedSeq = session.appendEvent("seat_state_save_failed", detectedVideoTimeMs, failedData);
            }
            appendTimelineEventQuietly(session, failedSeq, "seat_state_save_failed", detectedVideoTimeMs, failedData);
            return StreamDecision.CONTINUE;
        }
    }

    private StreamDecision handleTrackDisappeared(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        long eventSeq;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }
            Long recordId = parseOptionalPositiveLong(data.path("parking_record_id"));
            Long seatId = parseOptionalPositiveLong(data.path("seat_id"));
            if (seatId == null) {
                seatId = parseOptionalPositiveLong(data.path("original_seat_id"));
            }
            VehicleTrackState vs = recordId != null
                    ? session.findVehicleByRecordId(recordId)
                    : (seatId != null ? session.findVehicleBySeatId(seatId) : null);
            if (vs != null) {
                vs.disappeared = true;
                vs.disappearedVideoTimeMs = event.videoTimeMs();
                vs.observed = false;
                String trackId = extractOptionalText(data, "track_id");
                if (trackId != null) {
                    vs.trackId = trackId;
                }
            }
            eventSeq = session.appendEvent("track_disappeared", event.videoTimeMs(), data);
        }
        appendTimelineEventQuietly(session, eventSeq, "track_disappeared", event.videoTimeMs(), data);
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleProgress(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }
            JsonNode processedNode = data.path("processed_frames");
            if (processedNode.isIntegralNumber() && processedNode.asInt() >= 0) {
                session.processedFrames = Math.max(session.processedFrames, processedNode.asInt());
            }
            JsonNode totalNode = data.path("total_frames");
            if (totalNode.isIntegralNumber() && totalNode.asInt() > 0) {
                session.totalFrames = totalNode.asInt();
            }
            Long processedUntil = parseOptionalNonNegativeLong(data.path("processed_until_ms"));
            if (processedUntil != null) {
                session.processedUntilMs = session.processedUntilMs == null
                        ? processedUntil
                        : Math.max(session.processedUntilMs, processedUntil);
                if (processedUntil > session.maxObservedVideoTimeMs) {
                    session.maxObservedVideoTimeMs = processedUntil;
                }
            }
            session.appendEvent("progress", event.videoTimeMs(), data);
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleSourceComplete(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            Long processedUntil = parseOptionalNonNegativeLong(data.path("processed_until_ms"));
            if (processedUntil != null) {
                session.processedUntilMs = session.processedUntilMs == null
                        ? processedUntil
                        : Math.max(session.processedUntilMs, processedUntil);
                if (processedUntil > session.maxObservedVideoTimeMs) {
                    session.maxObservedVideoTimeMs = processedUntil;
                }
            }
            Long durationMs = parseOptionalNonNegativeLong(data.path("duration_ms"));
            if (durationMs != null && durationMs > session.maxObservedVideoTimeMs) {
                session.maxObservedVideoTimeMs = durationMs;
            }
            session.sourceCompleted = true;
        }
        return StreamDecision.COMPLETED;
    }

    private StreamDecision handlePythonError(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        String rawCode = extractOptionalText(data, "code");
        String code = rawCode == null ? "PYTHON_ERROR" : rawCode;
        String rawMessage = extractOptionalText(data, "message");
        String message = rawMessage == null ? "Python 출차 분석 중 오류가 발생했습니다." : rawMessage;
        boolean fatal = data.path("fatal").asBoolean(true);

        if (CODE_INITIAL_STATE_MISMATCH.equalsIgnoreCase(code)) {
            code = CODE_INITIAL_STATE_MISMATCH;
            message = MSG_INITIAL_STATE_MISMATCH;
            fatal = true;
        }

        if (fatal) {
            recordFatalFailure(session, code, message, true);
            return StreamDecision.HANDLED_FAILURE;
        }

        synchronized (session.stateLock) {
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }
            session.appendEvent("error", event.videoTimeMs(), new ErrorEventData(code, message, false));
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleAuxiliaryEvent(ActiveExitSession session, PythonExitEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.", true);
                return StreamDecision.HANDLED_FAILURE;
            }
            session.appendEvent(event.type(), event.videoTimeMs(), event.data());
        }
        return StreamDecision.CONTINUE;
    }

    private void finalizeCompletedSession(ActiveExitSession session) {
        long durationMs;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return;
            }
            durationMs = Math.max(0L, session.maxObservedVideoTimeMs);
        }

        FinalizedTimeline finalized;
        try {
            finalized = session.timelineWriter.finalizeAtomically(durationMs, session.initialSnapshot);
        } catch (TimelineLimitExceededException limit) {
            recordFatalFailure(session, limit.getCode(), limit.getMessage(), true);
            finalizeCanceledOrFailedSession(session);
            return;
        } catch (IOException ioError) {
            recordFatalFailure(
                    session,
                    "TIMELINE_FINALIZE_FAILED",
                    "분석 완료 후 타임라인 생성에 실패했습니다: " + ioError.getMessage(),
                    true);
            finalizeCanceledOrFailedSession(session);
            return;
        }

        synchronized (capacityLock) {
            long maxDisk = storageService.getMaxStorageDiskBytes();
            long targetBeforeAdd = maxDisk - finalized.timelineBytes();
            if (trackedDiskBytes.get() > targetBeforeAdd) {
                reclaimMediaDiskSpaceLocked(targetBeforeAdd, session.sessionId);
            }
            if (trackedDiskBytes.get() + finalized.timelineBytes() > maxDisk) {
                WookExitStorageService.deleteQuietly(finalized.timelineFile());
                recordFatalFailure(
                        session,
                        "STORAGE_LIMIT_EXCEEDED",
                        "타임라인 디스크 보관 한도를 초과했습니다.",
                        true);
                finalizeCanceledOrFailedSession(session);
                return;
            }
            trackedDiskBytes.addAndGet(finalized.timelineBytes());
        }

        String vehiclesJson;
        int processedFrames;
        Integer totalFrames;
        Long processedUntilMs;
        long lastSeq;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                WookExitStorageService.deleteQuietly(finalized.timelineFile());
                trackedDiskBytes.addAndGet(-finalized.timelineBytes());
                return;
            }
            session.timelineFile = finalized.timelineFile();
            session.timelineSizeBytes = finalized.timelineBytes();
            session.timelineReady = true;
            session.durationMs = durationMs;
            session.status = WookExitSessionEntity.STATUS_COMPLETED;
            session.finishedInstant = Instant.now();
            vehiclesJson = writeJson(snapshotVehiclesLocked(session));
            processedFrames = session.processedFrames;
            totalFrames = session.totalFrames;
            processedUntilMs = session.processedUntilMs;
            lastSeq = session.getLastEventSeq() + 1L;
        }

        LocalDateTime expiresAt = persistenceService.nowSeoul().plus(mediaRetention);
        persistenceService.updateSessionMilestone(new SessionMilestoneUpdate(
                session.sessionId,
                WookExitSessionEntity.STATUS_COMPLETED,
                vehiclesJson,
                processedFrames,
                totalFrames,
                processedUntilMs,
                durationMs,
                lastSeq,
                true,
                null,
                null,
                finalized.timelineFile().toAbsolutePath().toString(),
                finalized.timelineBytes(),
                expiresAt,
                true));
    }

    private void finalizeCanceledOrFailedSession(ActiveExitSession session) {
        String finalStatus;
        String errorCode;
        String errorMessage;
        long durationMs;
        int processedFrames;
        Integer totalFrames;
        Long processedUntilMs;
        String vehiclesJson;
        FinalizedTimeline finalized = null;

        synchronized (session.stateLock) {
            durationMs = Math.max(0L, session.maxObservedVideoTimeMs);
        }
        // 실패·취소된 세션도 수집된 시점 타임라인이 있으면 불변 파일로 마감해 복귀 조회에 활용한다.
        try {
            finalized = session.timelineWriter.finalizeAtomically(durationMs, session.initialSnapshot);
            trackedDiskBytes.addAndGet(finalized.timelineBytes());
        } catch (Throwable ignored) {
            session.timelineWriter.closeAndCleanupStaging();
        }

        synchronized (session.stateLock) {
            if (session.canceled.get()) {
                session.status = WookExitSessionEntity.STATUS_CANCELED;
            } else if (!WookExitSessionEntity.STATUS_FAILED.equals(session.status)) {
                session.status = WookExitSessionEntity.STATUS_FAILED;
            }
            if (finalized != null) {
                session.timelineFile = finalized.timelineFile();
                session.timelineSizeBytes = finalized.timelineBytes();
                session.timelineReady = true;
            }
            session.durationMs = durationMs;
            session.finishedInstant = Instant.now();
            finalStatus = session.status;
            errorCode = session.fatalErrorCode;
            errorMessage = session.fatalErrorMessage;
            processedFrames = session.processedFrames;
            totalFrames = session.totalFrames;
            processedUntilMs = session.processedUntilMs;
            vehiclesJson = writeJson(snapshotVehiclesLocked(session));
        }

        LocalDateTime expiresAt = persistenceService.nowSeoul().plus(mediaRetention);
        persistenceService.updateSessionMilestone(new SessionMilestoneUpdate(
                session.sessionId,
                finalStatus,
                vehiclesJson,
                processedFrames,
                totalFrames,
                processedUntilMs,
                durationMs,
                session.getLastEventSeq() + 1L,
                true,
                errorCode,
                errorMessage,
                finalized == null ? null : finalized.timelineFile().toAbsolutePath().toString(),
                finalized == null ? null : finalized.timelineBytes(),
                expiresAt,
                true));
    }

    private void emitCompleteIfNeededAndCloseStream(ActiveExitSession session) {
        synchronized (session.stateLock) {
            if (!session.completeEmitted) {
                String mediaUrl = hasReadableFile(session.mediaFile)
                        ? BASE_PATH + "/sessions/" + session.sessionId + "/media"
                        : null;
                String timelineUrl = (session.timelineReady && hasReadableFile(session.timelineFile))
                        ? BASE_PATH + "/sessions/" + session.sessionId + "/timeline"
                        : null;
                CompleteEventData completeData = new CompleteEventData(
                        session.status,
                        session.processedFrames,
                        session.processedUntilMs,
                        session.durationMs,
                        session.appliedCount,
                        session.failedApplyCount,
                        mediaUrl,
                        timelineUrl,
                        session.fatalErrorCode,
                        session.fatalErrorMessage);
                session.appendEvent("complete", session.durationMs, completeData);
                session.completeEmitted = true;
            }
            session.markStreamDone();
        }
    }

    private void recordFatalFailure(ActiveExitSession session, String code, String message, boolean emitErrorEvent) {
        synchronized (session.stateLock) {
            recordFatalFailureLocked(session, code, message, emitErrorEvent);
        }
    }

    private void recordFatalFailureLocked(ActiveExitSession session, String code, String message, boolean emitErrorEvent) {
        if (session.canceled.get() || session.isTerminal()) {
            return;
        }
        session.status = WookExitSessionEntity.STATUS_FAILED;
        session.fatalErrorCode = code;
        session.fatalErrorMessage = message;
        if (emitErrorEvent) {
            session.appendEvent("error", session.maxObservedVideoTimeMs > 0 ? session.maxObservedVideoTimeMs : null,
                    new ErrorEventData(code, message, true));
        }
    }

    private WookExitApplyLogEntity safeRecordFailedLog(
            ActiveExitSession session,
            String analysisVehicleId,
            String trackId,
            long sourceSeq,
            String sourceEventKey,
            Long parkingRecordId,
            Long vehicleId,
            String plate,
            Long seatId,
            String seatNo,
            Long detectedVideoTimeMs,
            String confidenceJson,
            String failureCode,
            String failureReason) {
        try {
            return persistenceService.recordFailedApplyLog(
                    session.sessionId,
                    session.branchId,
                    session.floorId,
                    session.zoneId,
                    analysisVehicleId,
                    trackId,
                    sourceSeq,
                    sourceEventKey,
                    parkingRecordId,
                    vehicleId,
                    plate,
                    seatId,
                    seatNo,
                    detectedVideoTimeMs,
                    confidenceJson,
                    failureCode,
                    failureReason);
        } catch (Throwable logFailure) {
            log.warn("실패 반영 로그 저장 실패: sessionId={}, error={}", session.sessionId, logFailure.getMessage());
            return null;
        }
    }

    private void appendTimelineEventQuietly(
            ActiveExitSession session, long eventSeq, String type, Long videoTimeMs, Object data) {
        try {
            session.timelineWriter.appendEvent(eventSeq, type, videoTimeMs, data);
        } catch (Throwable ignored) {
        }
    }

    // --- Status & Streaming Helpers ---

    private SessionStatusResponse buildSessionStatusResponse(
            WookExitSessionEntity entity,
            ActiveExitSession active) {
        boolean workerStillRunning = active != null && active.workerRunning.get();
        List<ApplyLogItem> applyLogs = persistenceService.loadApplyLogsWithUndoStatus(entity, workerStillRunning);

        String status;
        int processedFrames;
        Integer totalFrames;
        Long processedUntilMs;
        Long durationMs;
        long lastEventSeq;
        List<VehicleAnalysisResult> vehicles;
        SessionErrorInfo error;
        String mediaUrl;
        String timelineUrl;
        ExitContext initialSnapshot;

        if (active != null) {
            synchronized (active.stateLock) {
                status = active.status;
                processedFrames = active.processedFrames;
                totalFrames = active.totalFrames;
                processedUntilMs = active.processedUntilMs;
                durationMs = active.durationMs;
                lastEventSeq = active.getLastEventSeq();
                vehicles = snapshotVehiclesLocked(active);
                error = active.fatalErrorCode == null
                        ? null
                        : new SessionErrorInfo(active.fatalErrorCode, active.fatalErrorMessage);
                mediaUrl = hasReadableFile(active.mediaFile)
                        ? BASE_PATH + "/sessions/" + entity.getSessionId() + "/media"
                        : null;
                timelineUrl = (active.timelineReady && hasReadableFile(active.timelineFile))
                        ? BASE_PATH + "/sessions/" + entity.getSessionId() + "/timeline"
                        : null;
                initialSnapshot = active.initialSnapshot;
            }
        } else {
            status = entity.getStatus();
            processedFrames = entity.getProcessedFrames();
            totalFrames = entity.getTotalFrames();
            processedUntilMs = entity.getProcessedUntilMs();
            durationMs = entity.getDurationMs();
            lastEventSeq = entity.getLastEventSeq();
            initialSnapshot = parseExitContext(entity.getInitialSnapshotJson());
            vehicles = parseVehiclesOrSeedFromSnapshot(entity.getVehiclesJson(), initialSnapshot, applyLogs);
            error = entity.getErrorCode() == null
                    ? null
                    : new SessionErrorInfo(entity.getErrorCode(), entity.getErrorMessage());
            mediaUrl = hasReadableFile(entity.getMediaPath())
                    ? BASE_PATH + "/sessions/" + entity.getSessionId() + "/media"
                    : null;
            timelineUrl = hasReadableFile(entity.getTimelinePath())
                    ? BASE_PATH + "/sessions/" + entity.getSessionId() + "/timeline"
                    : null;
        }

        // DB 처리 로그 기준으로 각 차량 행의 최신 apply_status/apply_version 정합성 동기화
        if (!applyLogs.isEmpty() && !vehicles.isEmpty()) {
            Map<Long, ApplyLogItem> latestLogByRecord = new LinkedHashMap<>();
            for (ApplyLogItem logItem : applyLogs) {
                if (logItem.parkingRecordId() != null) {
                    latestLogByRecord.put(logItem.parkingRecordId(), logItem);
                }
            }
            List<VehicleAnalysisResult> synced = new ArrayList<>(vehicles.size());
            for (VehicleAnalysisResult v : vehicles) {
                ApplyLogItem logItem = v.parkingRecordId() == null ? null : latestLogByRecord.get(v.parkingRecordId());
                if (logItem != null) {
                    synced.add(new VehicleAnalysisResult(
                            v.analysisVehicleId(),
                            v.trackId(),
                            v.parkingRecordId(),
                            v.vehicleId(),
                            v.plate(),
                            v.originalSeatId(),
                            v.originalSeatNo(),
                            v.analysisStatus(),
                            v.observed(),
                            v.departed(),
                            v.detectedVideoTimeMs(),
                            v.disappeared(),
                            v.disappearedVideoTimeMs(),
                            v.confidence(),
                            logItem.eventId(),
                            logItem.applyStatus(),
                            logItem.version()));
                } else {
                    synced.add(v);
                }
            }
            vehicles = synced;
        }

        return new SessionStatusResponse(
                entity.getSessionId(),
                status,
                entity.getBranchId(),
                entity.getFloorId(),
                entity.getZoneId(),
                entity.getZoneName(),
                mediaUrl,
                timelineUrl,
                initialSnapshot,
                new SessionProgressInfo(
                        processedFrames,
                        totalFrames,
                        processedUntilMs,
                        durationMs,
                        lastEventSeq),
                vehicles,
                applyLogs,
                error);
    }

    private void streamInMemorySessionEvents(
            ActiveExitSession session,
            long afterSeq,
            HttpServletResponse response) {
        long cursor = afterSeq;
        while (!shuttingDown.get()) {
            List<ReactEventEnvelope> batch = new ArrayList<>();
            boolean done;
            synchronized (session.eventLogLock) {
                int size = session.eventLog.size();
                int startIndex = (int) Math.min(cursor, size);
                while (startIndex > 0 && session.eventLog.get(startIndex - 1).eventSeq() > cursor) {
                    startIndex--;
                }
                for (int i = startIndex; i < size; i++) {
                    ReactEventEnvelope env = session.eventLog.get(i);
                    if (env.eventSeq() > cursor) {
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
                cursor = batch.get(batch.size() - 1).eventSeq();
                done = session.streamDone && cursor >= session.lastEventSeq;
            }

            try {
                OutputStream out = response.getOutputStream();
                for (ReactEventEnvelope env : batch) {
                    out.write(eventWriter.writeValueAsBytes(env));
                    out.write('\n');
                }
                out.flush();
                response.flushBuffer();
            } catch (IOException clientDisconnected) {
                // 페이지 이동·GET 연결 종료는 분석을 취소하지 않는다.
                return;
            }

            if (done) {
                return;
            }
        }
    }

    private WookExitSessionEntity requireOwnedSessionEntity(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw WookExitException.sessionNotFound();
        }
        WookExitSessionEntity entity = persistenceService.findSessionEntity(sessionId)
                .orElseThrow(WookExitException::sessionNotFound);
        persistenceService.verifyAdminSessionOwnership(loginUser, entity.getAdminId(), entity.getBranchId());
        return entity;
    }

    // --- Cleanup & Quota Management (DB 반영 이력은 절대 삭제하지 않음) ---

    private void cleanupExpiredResourcesSafe() {
        try {
            synchronized (capacityLock) {
                cleanupExpiredMediaAndMemoryLocked();
            }
        } catch (Throwable ignored) {
        }
    }

    private void cleanupExpiredMediaAndMemoryLocked() {
        // 1) 만료된 미디어·타임라인 파일만 디스크에서 정리 (PostgreSQL 반영 로그는 보존)
        List<WookExitSessionEntity> expired = persistenceService.findSessionsWithExpiredMedia();
        for (WookExitSessionEntity entity : expired) {
            if (hasActiveExportReaders(entity.getSessionId())) {
                continue;
            }
            ActiveExitSession active = activeSessions.get(entity.getSessionId());
            if (active != null && (active.workerRunning.get()
                    || active.activeMediaReaders.get() > 0
                    || active.activeTimelineReaders.get() > 0)) {
                continue;
            }
            deleteSessionMediaFilesOnly(entity, active);
        }

        // 2) 오래된 종료 세션만 메모리 캐시에서 제거 (DB에는 영구 보관)
        Instant now = Instant.now();
        for (ActiveExitSession session : List.copyOf(activeSessions.values())) {
            boolean evictable;
            synchronized (session.stateLock) {
                evictable = !session.workerRunning.get()
                        && session.isTerminal()
                        && session.finishedInstant != null
                        && Duration.between(session.finishedInstant, now).compareTo(inMemorySessionTtl) >= 0
                        && session.activeSubscribers.get() == 0
                        && session.activeMediaReaders.get() == 0
                        && session.activeTimelineReaders.get() == 0;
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
        List<ActiveExitSession> candidates = new ArrayList<>();
        for (ActiveExitSession s : activeSessions.values()) {
            if (s.sessionId.equals(protectedSessionId)) {
                continue;
            }
            synchronized (s.stateLock) {
                if (!s.workerRunning.get()
                        && s.isTerminal()
                        && s.activeSubscribers.get() == 0
                        && s.activeMediaReaders.get() == 0
                        && s.activeTimelineReaders.get() == 0) {
                    candidates.add(s);
                }
            }
        }
        candidates.sort(Comparator.comparing(s -> s.finishedInstant == null ? Instant.EPOCH : s.finishedInstant));
        int evicted = 0;
        for (ActiveExitSession c : candidates) {
            if (evicted >= count) {
                break;
            }
            activeSessions.remove(c.sessionId, c);
            evicted++;
        }
    }

    private void reclaimMediaDiskSpaceLocked(long targetBytes, String protectedSessionId) {
        List<WookExitSessionEntity> candidates = persistenceService.findFinishedSessionsWithMediaOldestFirst();
        for (WookExitSessionEntity entity : candidates) {
            if (trackedDiskBytes.get() <= targetBytes) {
                break;
            }
            if (entity.getSessionId().equals(protectedSessionId)
                    || hasActiveExportReaders(entity.getSessionId())) {
                continue;
            }
            ActiveExitSession active = activeSessions.get(entity.getSessionId());
            if (active != null && (active.workerRunning.get()
                    || active.activeMediaReaders.get() > 0
                    || active.activeTimelineReaders.get() > 0)) {
                continue;
            }
            deleteSessionMediaFilesOnly(entity, active);
        }
    }

    private void deleteSessionMediaFilesOnly(WookExitSessionEntity entity, ActiveExitSession active) {
        long freed = 0L;
        if (entity.getMediaPath() != null) {
            freed += WookExitStorageService.deleteAndMeasureFreedBytes(Path.of(entity.getMediaPath()));
        }
        if (entity.getTimelinePath() != null) {
            freed += WookExitStorageService.deleteAndMeasureFreedBytes(Path.of(entity.getTimelinePath()));
        }
        if (freed > 0L) {
            final long freedBytes = freed;
            trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - freedBytes));
        }
        if (active != null) {
            synchronized (active.stateLock) {
                active.mediaFile = null;
                active.timelineFile = null;
                active.timelineReady = false;
            }
        }
        // DB에서 미디어 경로만 지우고, 세션·초기 스냅샷·반영 로그는 절대 삭제하지 않는다.
        persistenceService.clearExpiredMediaPaths(entity.getSessionId());
        WookAnalysisVideoExportService exportService = exportServiceProvider.getIfAvailable();
        if (exportService != null) {
            exportService.expireSessionExports(WookAnalysisVideoExportEntity.TYPE_EXIT, entity.getSessionId());
        }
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

    private void releaseActiveSlotOnce(ActiveExitSession session) {
        if (session.slotReleased.compareAndSet(false, true)) {
            activeSessionCount.decrementAndGet();
        }
    }

    // --- Serialization & Parsing Helpers ---

    private List<VehicleAnalysisResult> snapshotVehicles(ActiveExitSession session) {
        synchronized (session.stateLock) {
            return snapshotVehiclesLocked(session);
        }
    }

    private List<VehicleAnalysisResult> snapshotVehiclesLocked(ActiveExitSession session) {
        List<VehicleAnalysisResult> rows = new ArrayList<>(session.vehiclesByRecordId.size());
        for (VehicleTrackState vs : session.vehiclesByRecordId.values()) {
            rows.add(vs.toDto());
        }
        return rows;
    }

    private ExitContext parseExitContext(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(json, ExitContext.class);
        } catch (JacksonException e) {
            return null;
        }
    }

    private List<VehicleAnalysisResult> parseVehiclesOrSeedFromSnapshot(
            String vehiclesJson,
            ExitContext snapshot,
            List<ApplyLogItem> applyLogs) {
        if (vehiclesJson != null && !vehiclesJson.isBlank()) {
            try {
                return jsonMapper.readValue(vehiclesJson, VEHICLE_LIST_TYPE);
            } catch (JacksonException ignored) {
            }
        }
        if (snapshot == null || snapshot.seats() == null) {
            return List.of();
        }
        Map<Long, ApplyLogItem> logsByRecord = new LinkedHashMap<>();
        for (ApplyLogItem logItem : applyLogs) {
            if (logItem.parkingRecordId() != null) {
                logsByRecord.put(logItem.parkingRecordId(), logItem);
            }
        }
        List<VehicleAnalysisResult> rows = new ArrayList<>();
        for (ExitContextSeat seat : snapshot.seats()) {
            if (seat.parkingRecordId() == null) {
                continue;
            }
            ApplyLogItem logItem = logsByRecord.get(seat.parkingRecordId());
            boolean departed = logItem != null && !WookExitApplyLogEntity.STATUS_FAILED.equals(logItem.applyStatus());
            rows.add(new VehicleAnalysisResult(
                    logItem == null ? null : logItem.analysisVehicleId(),
                    logItem == null ? null : logItem.trackId(),
                    seat.parkingRecordId(),
                    seat.vehicleId(),
                    seat.plate(),
                    seat.seatId(),
                    seat.seatNo(),
                    departed ? RecordStatus.EXITING.name() : RecordStatus.PARKED.name(),
                    null,
                    departed,
                    logItem == null ? null : logItem.detectedVideoTimeMs(),
                    false,
                    null,
                    logItem == null ? null : logItem.confidence(),
                    logItem == null ? null : logItem.eventId(),
                    logItem == null ? null : logItem.applyStatus(),
                    logItem == null ? null : logItem.version()));
        }
        return rows;
    }

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private static long resolveFramePtsMs(JsonNode data, Long fallbackVideoTimeMs) {
        Long pts = parseOptionalNonNegativeLong(data.path("pts_ms"));
        if (pts != null) {
            return pts;
        }
        return fallbackVideoTimeMs != null ? fallbackVideoTimeMs : 0L;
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

    private static Long parseOptionalPositiveLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            long val = node.asLong();
            return val > 0L ? val : null;
        }
        return null;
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

    private static boolean hasReadableFile(String pathStr) {
        if (pathStr == null || pathStr.isBlank()) {
            return false;
        }
        return hasReadableFile(Path.of(pathStr));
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

    // --- Inner State Classes ---

    private static final class VehicleTrackState {
        final long parkingRecordId;
        final long vehicleId;
        final String plate;
        final long originalSeatId;
        final String originalSeatNo;

        String analysisVehicleId;
        String trackId;
        String analysisStatus = RecordStatus.PARKED.name();
        Boolean observed;
        boolean departed;
        Long detectedVideoTimeMs;
        boolean disappeared;
        Long disappearedVideoTimeMs;
        JsonNode confidence;
        String applyEventId;
        String applyStatus;
        Integer applyVersion;

        VehicleTrackState(ExitContextSeat seat) {
            this.parkingRecordId = seat.parkingRecordId();
            this.vehicleId = seat.vehicleId();
            this.plate = seat.plate();
            this.originalSeatId = seat.seatId();
            this.originalSeatNo = seat.seatNo();
        }

        VehicleAnalysisResult toDto() {
            return new VehicleAnalysisResult(
                    analysisVehicleId,
                    trackId,
                    parkingRecordId,
                    vehicleId,
                    plate,
                    originalSeatId,
                    originalSeatNo,
                    analysisStatus,
                    observed,
                    departed,
                    detectedVideoTimeMs,
                    disappeared,
                    disappearedVideoTimeMs,
                    confidence,
                    applyEventId,
                    applyStatus,
                    applyVersion);
        }
    }

    private static final class ActiveExitSession {
        final String sessionId;
        final Long ownerAdminId;
        final Long branchId;
        final Long floorId;
        final Long zoneId;
        final ExitContext initialSnapshot;
        final Map<Long, ExitContextSeat> parkedSeatsBySeatId;
        final String exitContextJson;
        final String mediaFilename;
        final MediaType mediaType;
        final TimelineWriter timelineWriter;
        final int maxEventsPerSession;

        final Object stateLock = new Object();
        final Object eventLogLock = new Object();
        final AtomicBoolean canceled = new AtomicBoolean(false);
        final AtomicBoolean workerStarted = new AtomicBoolean(false);
        final AtomicBoolean workerRunning = new AtomicBoolean(true);
        final AtomicBoolean slotReleased = new AtomicBoolean(false);
        final AtomicInteger activeSubscribers = new AtomicInteger(0);
        final AtomicInteger activeMediaReaders = new AtomicInteger(0);
        final AtomicInteger activeTimelineReaders = new AtomicInteger(0);

        final List<ReactEventEnvelope> eventLog = new ArrayList<>();
        final Set<Long> seenSeqs = new HashSet<>();
        final Set<Long> handledRecordIds = new HashSet<>();
        final Map<Long, VehicleTrackState> vehiclesByRecordId = new LinkedHashMap<>();
        final Map<Long, VehicleTrackState> vehiclesBySeatId = new LinkedHashMap<>();

        volatile Future<?> workerFuture;
        StreamHandle activeStreamHandle;

        Path mediaFile;
        long mediaSizeBytes;
        Path timelineFile;
        long timelineSizeBytes;
        boolean timelineReady;

        String status = WookExitSessionEntity.STATUS_VALIDATING;
        boolean initialValidated;
        boolean sourceCompleted;
        boolean completeEmitted;
        boolean streamDone;
        int processedFrames;
        Integer totalFrames;
        Long processedUntilMs;
        long maxObservedVideoTimeMs;
        Long durationMs;
        int appliedCount;
        int failedApplyCount;
        String fatalErrorCode;
        String fatalErrorMessage;
        long lastEventSeq;
        Instant finishedInstant;

        ActiveExitSession(
                String sessionId,
                AuthorizedExitZoneSnapshot snapshot,
                String exitContextJson,
                Path mediaFile,
                long mediaSizeBytes,
                String mediaFilename,
                MediaType mediaType,
                TimelineWriter timelineWriter,
                int maxEventsPerSession) {
            this.sessionId = sessionId;
            this.ownerAdminId = snapshot.adminId();
            this.branchId = snapshot.branchId();
            this.floorId = snapshot.floorId();
            this.zoneId = snapshot.zoneId();
            this.initialSnapshot = snapshot.exitContext();
            this.parkedSeatsBySeatId = snapshot.parkedSeatsBySeatId();
            this.exitContextJson = exitContextJson;
            this.mediaFile = mediaFile;
            this.mediaSizeBytes = mediaSizeBytes;
            this.mediaFilename = mediaFilename;
            this.mediaType = mediaType;
            this.timelineWriter = timelineWriter;
            this.maxEventsPerSession = maxEventsPerSession;

            for (ExitContextSeat seat : snapshot.parkedSeatsBySeatId().values()) {
                VehicleTrackState vs = new VehicleTrackState(seat);
                this.vehiclesByRecordId.put(seat.parkingRecordId(), vs);
                this.vehiclesBySeatId.put(seat.seatId(), vs);
            }
        }

        boolean isTerminal() {
            return WookExitSessionEntity.STATUS_COMPLETED.equals(status)
                    || WookExitSessionEntity.STATUS_FAILED.equals(status)
                    || WookExitSessionEntity.STATUS_CANCELED.equals(status);
        }

        boolean canAppendEvents(int count) {
            synchronized (eventLogLock) {
                return eventLog.size() + count <= maxEventsPerSession - 2;
            }
        }

        long appendEvent(String type, Long videoTimeMs, Object data) {
            synchronized (eventLogLock) {
                long seq = ++lastEventSeq;
                eventLog.add(new ReactEventEnvelope(sessionId, seq, type, videoTimeMs, data));
                eventLogLock.notifyAll();
                return seq;
            }
        }

        long getLastEventSeq() {
            synchronized (eventLogLock) {
                return lastEventSeq;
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

        VehicleTrackState findVehicleByRecordId(Long recordId) {
            return recordId == null ? null : vehiclesByRecordId.get(recordId);
        }

        VehicleTrackState findVehicleBySeatId(Long seatId) {
            return seatId == null ? null : vehiclesBySeatId.get(seatId);
        }
    }
}
