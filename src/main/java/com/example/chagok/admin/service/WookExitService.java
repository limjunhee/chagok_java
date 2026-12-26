package com.example.chagok.admin.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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
import com.example.chagok.admin.model.dto.WookExitDtos.ApplyLogItem;
import com.example.chagok.admin.model.dto.WookExitDtos.CompleteEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.ErrorEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContext;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContextSeat;
import com.example.chagok.admin.model.dto.WookExitDtos.ReactEventEnvelope;
import com.example.chagok.admin.model.dto.WookExitDtos.SeatStateSavedEventData;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionErrorInfo;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionProgressInfo;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoRequest;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.VehicleAnalysisResult;
import com.example.chagok.admin.service.WookAnalysisVideoExportService.ExportSourceRequest;
import com.example.chagok.admin.service.WookExitPersistenceService.AuthorizedAdminBranch;
import com.example.chagok.admin.service.WookExitPersistenceService.AuthorizedExitZoneSnapshot;
import com.example.chagok.admin.service.WookExitPersistenceService.ManualDepartureCommand;
import com.example.chagok.admin.service.WookExitPersistenceService.ManualSaveResult;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 출차 분석(주차면 이탈 관리) 서비스 (인메모리 세션 + 수동 저장).
 * - DB 세션/로그 테이블 없이 서버 메모리로 페이지 이동·새로고침 복귀를 지원한다.
 * - Python seat_departed 이벤트 시 자동 DB 반영하지 않고, 관리자의 명시적 수동 저장 API로만 반영한다.
 * - 되돌리기(Undo) 기능은 수동 저장 전환에 따라 비활성화된다.
 */
@Service
@Slf4j
public class WookExitService {

    public static final String BASE_PATH = "/api/admin/wook-exit/v1";
    public static final String CODE_INITIAL_STATE_MISMATCH = "INITIAL_STATE_MISMATCH";
    public static final String MSG_INITIAL_STATE_MISMATCH = "출차영상을 확인해주세요";

    public static final String STATUS_VALIDATING = "VALIDATING";
    public static final String STATUS_ANALYZING = "ANALYZING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELED = "CANCELED";

    private static final long SUBSCRIBER_WAIT_MS = 5_000L;

    private final WookExitPersistenceService persistenceService;
    private final WookExitPythonClient pythonClient;
    private final WookExitStorageService storageService;
    private final ObjectProvider<WookAnalysisVideoExportService> exportServiceProvider;
    private final JsonMapper jsonMapper;
    private final ObjectWriter eventWriter;

    private final int maxActiveSessions;
    private final int maxStoredSessions;
    private final int maxEventsPerSession;
    private final int maxSeenSeqsPerSession;
    private final int maxSubscribersPerSession;
    private final Duration completedSessionTtl;
    private final Duration finishedSessionTtl;

    private final ExecutorService sessionExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, ActiveExitSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<AdminBranchKey, ActiveExitSession> latestByOwner = new ConcurrentHashMap<>();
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
            @Value("${app.wook-exit.max-in-memory-sessions:50}") int maxStoredSessions,
            @Value("${app.wook-exit.max-events-per-session:20000}") int maxEventsPerSession,
            @Value("${app.wook-exit.max-seen-seqs-per-session:40000}") int maxSeenSeqsPerSession,
            @Value("${app.wook-exit.max-subscribers-per-session:8}") int maxSubscribersPerSession,
            @Value("${app.wook-exit.media-retention:PT2H}") String completedSessionTtl,
            @Value("${app.wook-exit.in-memory-session-ttl:PT30M}") String finishedSessionTtl,
            @Value("${app.wook-exit.cleanup-interval:PT1M}") String cleanupInterval) {
        this.persistenceService = persistenceService;
        this.pythonClient = pythonClient;
        this.storageService = storageService;
        this.exportServiceProvider = exportServiceProvider;
        this.jsonMapper = jsonMapper;
        this.eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        this.maxStoredSessions = Math.max(this.maxActiveSessions, maxStoredSessions);
        this.maxEventsPerSession = Math.max(8, maxEventsPerSession);
        this.maxSeenSeqsPerSession = Math.max(this.maxEventsPerSession, maxSeenSeqsPerSession);
        this.maxSubscribersPerSession = Math.max(1, maxSubscribersPerSession);
        this.completedSessionTtl = Duration.parse(completedSessionTtl);
        this.finishedSessionTtl = Duration.parse(finishedSessionTtl);

        this.sessionExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions, daemonThreadFactory("wook-exit-session-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("wook-exit-cleanup-"));

        long cleanupPeriodMs = Math.max(1_000L, Duration.parse(cleanupInterval).toMillis());
        this.cleanupExecutor.scheduleWithFixedDelay(
                this::cleanupExpiredSessionsSafe,
                cleanupPeriodMs,
                cleanupPeriodMs,
                TimeUnit.MILLISECONDS);
    }

    public SessionAcceptedResponse createSession(LoginUser loginUser, Long zoneId, MultipartFile file) {
        if (shuttingDown.get()) {
            throw WookExitException.serviceUnavailable("SERVER_SHUTTING_DOWN", "서버가 종료 중입니다.");
        }
        persistenceService.verifyAdmin(loginUser);
        if (file == null || file.isEmpty()) {
            throw WookExitException.badRequest("INVALID_VIDEO_FILE", "출차 분석용 영상 파일이 필요합니다.");
        }

        AuthorizedExitZoneSnapshot snapshot = persistenceService.loadInitialZoneSnapshot(loginUser, zoneId);
        String exitContextJson = writeJson(snapshot.exitContext());

        synchronized (capacityLock) {
            cleanupExpiredSessionsLocked();
            if (sessions.size() >= maxStoredSessions) {
                evictOldestFinishedSessionsLocked(sessions.size() - maxStoredSessions + 1, null);
            }
            if (sessions.size() >= maxStoredSessions) {
                throw WookExitException.tooManyRequests(
                        "SESSION_STORE_FULL", "출차 분석 세션 보관 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.");
            }
            long maxDisk = storageService.getMaxStorageDiskBytes();
            if (trackedDiskBytes.get() >= maxDisk) {
                reclaimDiskSpaceLocked(maxDisk - 1L, null);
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
                    reclaimDiskSpaceLocked(targetBeforeAdd, sessionId);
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

            sessions.put(sessionId, session);
            latestByOwner.put(new AdminBranchKey(snapshot.adminId(), snapshot.branchId()), session);

            ActiveExitSession taskSession = session;
            session.workerFuture = sessionExecutor.submit(() -> runSession(taskSession));
            submitted = true;

            return new SessionAcceptedResponse(sessionId, STATUS_VALIDATING);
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
                    sessions.remove(session.sessionId, session);
                    latestByOwner.remove(new AdminBranchKey(session.ownerAdminId, session.branchId), session);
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
        ActiveExitSession session = latestByOwner.get(new AdminBranchKey(auth.adminId(), auth.branchId()));
        if (session == null) {
            return Optional.empty();
        }
        synchronized (session.stateLock) {
            if (session.retired) {
                return Optional.empty();
            }
        }
        return Optional.of(buildSessionStatusResponse(session));
    }

    public SessionStatusResponse getSessionStatus(LoginUser loginUser, String sessionId) {
        ActiveExitSession session = requireOwnedSession(loginUser, sessionId);
        return buildSessionStatusResponse(session);
    }

    public void streamEvents(
            LoginUser loginUser,
            String sessionId,
            long afterSeq,
            HttpServletResponse response) {
        if (afterSeq < 0) {
            throw WookExitException.badRequest("INVALID_AFTER_SEQ", "after_seq는 0 이상이어야 합니다.");
        }
        ActiveExitSession session = requireOwnedSession(loginUser, sessionId);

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
        ActiveExitSession session = requireOwnedSession(loginUser, sessionId);

        Path mediaFile;
        MediaType mediaType;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookExitException.sessionNotFound();
            }
            mediaFile = session.mediaFile;
            mediaType = session.mediaType;
            session.activeMediaReaders.incrementAndGet();
        }

        try {
            storageService.streamMedia(
                    mediaFile, mediaType, rangeHeader, headOnly, sessionId, request, response);
        } finally {
            session.activeMediaReaders.decrementAndGet();
        }
    }

    public void streamTimeline(LoginUser loginUser, String sessionId, HttpServletResponse response) {
        ActiveExitSession session = requireOwnedSession(loginUser, sessionId);

        Path timelineFile;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookExitException.sessionNotFound();
            }
            if (!session.timelineReady || session.timelineFile == null) {
                throw WookExitException.conflict("EXIT_TIMELINE_NOT_READY", "타임라인이 아직 준비되지 않았습니다.");
            }
            timelineFile = session.timelineFile;
            session.activeTimelineReaders.incrementAndGet();
        }

        try {
            storageService.streamTimelineJson(timelineFile, response);
        } finally {
            session.activeTimelineReaders.decrementAndGet();
        }
    }

    /**
     * 수동 저장 API:
     * 출차 분석에서 이탈(departed)이 확인된 차량 한 대를 관리자가 수동으로 DB(EXITING / EMPTY)에 반영한다.
     */
    public ApplyLogItem saveVehicleDeparture(LoginUser loginUser, String sessionId, Long parkingRecordId) {
        if (parkingRecordId == null || parkingRecordId <= 0L) {
            throw WookExitException.badRequest("INVALID_RECORD_ID", "유효한 parkingRecordId가 필요합니다.");
        }
        ActiveExitSession session = requireOwnedSession(loginUser, sessionId);

        synchronized (session.saveLock) {
            VehicleTrackState vs;
            Long vehicleId;
            Long seatId;
            String analysisVehicleId;
            String trackId;
            Long detectedVideoTimeMs;
            JsonNode confidence;
            long sourceSeq;

            synchronized (session.stateLock) {
                if (session.retired) {
                    throw WookExitException.sessionNotFound();
                }
                if (session.workerRunning.get() || !STATUS_COMPLETED.equals(session.status)) {
                    throw WookExitException.conflict(
                            "SESSION_NOT_COMPLETED", "분석이 완료(COMPLETED)된 뒤에만 수동 저장할 수 있습니다.");
                }
                vs = session.findVehicleByRecordId(parkingRecordId);
                if (vs == null) {
                    throw WookExitException.notFound("VEHICLE_NOT_FOUND", "해당 세션에서 차량 분석 결과를 찾을 수 없습니다.");
                }
                if (!vs.departed) {
                    throw WookExitException.conflict(
                            "VEHICLE_NOT_DEPARTED", "주차면 이탈이 확인된 차량만 저장할 수 있습니다.");
                }
                // 이미 수동 저장된 경우 기존 결과 멱등 반환
                if ("APPLIED".equals(vs.applyStatus) && vs.savedLogItem != null) {
                    return vs.savedLogItem;
                }
                vehicleId = vs.vehicleId;
                seatId = vs.originalSeatId;
                analysisVehicleId = vs.analysisVehicleId;
                trackId = vs.trackId;
                detectedVideoTimeMs = vs.detectedVideoTimeMs;
                confidence = vs.confidence;
                sourceSeq = vs.departedSourceSeq;
            }

            ManualSaveResult saved = persistenceService.saveManualDeparture(new ManualDepartureCommand(
                    session.sessionId,
                    session.branchId,
                    session.floorId,
                    session.zoneId,
                    parkingRecordId,
                    vehicleId,
                    seatId));

            ApplyLogItem item = new ApplyLogItem(
                    saved.eventId(),
                    1,
                    "APPLIED",
                    false,
                    "수동 저장 방식에서는 되돌리기를 지원하지 않습니다.",
                    parkingRecordId,
                    vehicleId,
                    saved.plateNumber(),
                    seatId,
                    saved.seatNo(),
                    analysisVehicleId,
                    trackId,
                    sourceSeq,
                    detectedVideoTimeMs,
                    confidence,
                    RecordStatus.PARKED.name(),
                    RecordStatus.EXITING.name(),
                    OccupancyStatus.OCCUPIED.name(),
                    OccupancyStatus.EMPTY.name(),
                    saved.beforeVehicleSeatId(),
                    null,
                    WookExitPersistenceService.toSeoulOffset(saved.appliedAt()),
                    null,
                    null,
                    null);

            synchronized (session.stateLock) {
                vs.applyEventId = saved.eventId();
                vs.applyStatus = "APPLIED";
                vs.applyVersion = 1;
                vs.savedLogItem = item;
                session.appliedCount++;
                session.applyLogs.add(item);

                session.appendEvent(
                        "seat_state_saved",
                        detectedVideoTimeMs,
                        new SeatStateSavedEventData(
                                saved.eventId(),
                                1,
                                "APPLIED",
                                analysisVehicleId,
                                trackId,
                                parkingRecordId,
                                vehicleId,
                                saved.plateNumber(),
                                seatId,
                                saved.seatNo(),
                                RecordStatus.EXITING.name(),
                                OccupancyStatus.EMPTY.name(),
                                null,
                                null,
                                detectedVideoTimeMs,
                                WookExitPersistenceService.toSeoulOffset(saved.appliedAt())));
            }

            return item;
        }
    }

    public UndoResponse undoEvent(LoginUser loginUser, String sessionId, String eventId, UndoRequest request) {
        requireOwnedSession(loginUser, sessionId);
        throw WookExitException.conflict("UNDO_DISABLED", "출차 분석은 수동 저장 방식이므로 되돌리기를 지원하지 않습니다.");
    }

    public ExportAcceptedResponse createExport(LoginUser loginUser, String sessionId) {
        WookAnalysisVideoExportService exportService = requireExportService();
        ActiveExitSession session = requireOwnedSession(loginUser, sessionId);

        Path mediaFile;
        String mediaFilename;
        MediaType mediaType;
        Path timelineFile;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookExitException.sessionNotFound();
            }
            if (session.workerRunning.get() || !STATUS_COMPLETED.equals(session.status)) {
                throw WookExitException.conflict(
                        "SESSION_NOT_COMPLETED",
                        "전체 분석이 완료(COMPLETED)된 세션에서만 분석 영상을 생성할 수 있습니다.");
            }
            if (!session.timelineReady || !hasReadableFile(session.mediaFile) || !hasReadableFile(session.timelineFile)) {
                throw WookExitException.conflict(
                        "EXPORT_SOURCE_NOT_READY",
                        "분석 영상 생성에 필요한 원본 영상 또는 확정된 타임라인을 사용할 수 없습니다.");
            }
            mediaFile = session.mediaFile;
            mediaFilename = session.mediaFilename;
            mediaType = session.mediaType;
            timelineFile = session.timelineFile;
            session.activeMediaReaders.incrementAndGet();
            session.activeTimelineReaders.incrementAndGet();
        }

        AtomicBoolean released = new AtomicBoolean(false);
        Runnable releaseLease = () -> {
            if (released.compareAndSet(false, true)) {
                session.activeMediaReaders.decrementAndGet();
                session.activeTimelineReaders.decrementAndGet();
            }
        };

        return exportService.createOrReuseExport(new ExportSourceRequest(
                WookAnalysisVideoExportService.TYPE_EXIT,
                session.sessionId,
                session.ownerAdminId,
                session.branchId,
                mediaFile,
                mediaFilename,
                mediaType,
                timelineFile,
                releaseLease));
    }

    public ExportStatusResponse getExportStatus(LoginUser loginUser, String sessionId, String exportId) {
        WookAnalysisVideoExportService exportService = requireExportService();
        AuthorizedAdminBranch owner = resolveExportOwner(loginUser, sessionId);
        return exportService.getExportStatus(
                WookAnalysisVideoExportService.TYPE_EXIT,
                sessionId,
                exportId,
                BASE_PATH,
                owner.adminId(),
                owner.branchId());
    }

    public void downloadExport(
            LoginUser loginUser, String sessionId, String exportId, HttpServletResponse response) {
        WookAnalysisVideoExportService exportService = requireExportService();
        AuthorizedAdminBranch owner = resolveExportOwner(loginUser, sessionId);
        exportService.downloadExport(
                WookAnalysisVideoExportService.TYPE_EXIT,
                sessionId,
                exportId,
                owner.adminId(),
                owner.branchId(),
                response);
    }

    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        ActiveExitSession active = requireOwnedSession(loginUser, sessionId);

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
        for (ActiveExitSession session : sessions.values()) {
            session.canceled.set(true);
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            session.markStreamDone();
            session.timelineWriter.closeAndCleanupStaging();
            deleteSessionFiles(session);
        }
        sessions.clear();
        latestByOwner.clear();
        sessionExecutor.shutdownNow();
    }

    // --- Background Worker ---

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
                recordFatalFailure(session, code, message);
                finalizeCanceledOrFailedSession(session);
                return;
            }
            if (outcome.status() == OutcomeStatus.HANDLED_FAILURE) {
                finalizeCanceledOrFailedSession(session);
                return;
            }

            boolean initialValidated;
            synchronized (session.stateLock) {
                initialValidated = session.initialValidated;
            }
            if (!initialValidated) {
                recordFatalFailure(
                        session,
                        "INITIAL_VALIDATION_MISSING",
                        "초기 상태 검증(initial_validated) 없이 분석이 종료되었습니다.");
                finalizeCanceledOrFailedSession(session);
                return;
            }

            finalizeCompletedSession(session);
        } catch (Throwable unexpected) {
            if (!session.canceled.get()) {
                log.error("출차 분석 세션 처리 중 오류 sessionId={}", session.sessionId, unexpected);
                String msg = (unexpected.getMessage() == null || unexpected.getMessage().isBlank())
                        ? "출차 분석 처리 중 내부 오류가 발생했습니다."
                        : unexpected.getMessage();
                recordFatalFailure(session, "INTERNAL_ERROR", msg);
            }
            finalizeCanceledOrFailedSession(session);
        } finally {
            session.abortActiveStreamHandle();
            session.timelineWriter.closeAndCleanupStaging();
            session.workerRunning.set(false);
            releaseActiveSlotOnce(session);
            emitCompleteIfNeededAndCloseStream(session);
        }
    }

    private StreamDecision handlePythonEvent(ActiveExitSession session, PythonExitEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.seenSeqs.add(event.seq())) {
                return StreamDecision.CONTINUE;
            }
            if (session.seenSeqs.size() > maxSeenSeqsPerSession) {
                recordFatalFailureLocked(
                        session,
                        "SEQ_TRACKING_LIMIT_EXCEEDED",
                        "Python 이벤트 시퀀스 추적 한도를 초과했습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }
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
            recordFatalFailure(session, CODE_INITIAL_STATE_MISMATCH, MSG_INITIAL_STATE_MISMATCH);
            return StreamDecision.HANDLED_FAILURE;
        }

        long eventSeq;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }
            session.initialValidated = true;
            session.status = STATUS_ANALYZING;
            eventSeq = session.appendEvent("initial_validated", event.videoTimeMs(), data);
        }

        try {
            session.timelineWriter.appendEvent(eventSeq, "initial_validated", event.videoTimeMs(), data);
        } catch (TimelineLimitExceededException limit) {
            recordFatalFailure(session, limit.getCode(), limit.getMessage());
            return StreamDecision.HANDLED_FAILURE;
        } catch (IOException ioError) {
            recordFatalFailure(session, "TIMELINE_WRITE_ERROR", "타임라인 기록에 실패했습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }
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
                        session, "INVALID_EVENT", "initial_validated 이전에 tracking_frame을 수신할 수 없습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }

            if (ptsMs > session.maxObservedVideoTimeMs) {
                session.maxObservedVideoTimeMs = ptsMs;
            }
            Long processedMs = parseOptionalNonNegativeLong(data.path("processed_until_ms"));
            if (processedMs != null) {
                session.processedUntilMs = session.processedUntilMs == null
                        ? processedMs
                        : Math.max(session.processedUntilMs, processedMs);
                if (processedMs > session.maxObservedVideoTimeMs) {
                    session.maxObservedVideoTimeMs = processedMs;
                }
            }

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
                    String avid = extractOptionalText(track, "analysis_vehicle_id");
                    if (avid != null) vs.analysisVehicleId = avid;
                    String tid = extractOptionalText(track, "track_id");
                    if (tid != null) vs.trackId = tid;
                    if (track.path("observed").isBoolean()) {
                        vs.observed = track.path("observed").asBoolean();
                    }
                    String status = extractOptionalText(track, "analysis_status");
                    if (status != null && !vs.departed) {
                        vs.analysisStatus = status;
                    }
                    JsonNode conf = track.path("confidence");
                    if (conf != null && conf.isObject()) {
                        vs.confidence = conf;
                    }
                }
            }

            session.processedFrames++;
            session.appendEvent("tracking_frame", ptsMs, data);
        }

        try {
            session.timelineWriter.appendFrame(ptsMs, data);
        } catch (TimelineLimitExceededException limit) {
            recordFatalFailure(session, limit.getCode(), limit.getMessage());
            return StreamDecision.HANDLED_FAILURE;
        } catch (IOException ioError) {
            recordFatalFailure(session, "TIMELINE_WRITE_ERROR", "타임라인 프레임 기록에 실패했습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }
        return StreamDecision.CONTINUE;
    }

    /**
     * 수동 저장 모드: seat_departed를 수신하면 분석 결과와 타임라인에만 기록하고,
     * 실제 DB 반영(EXITING / EMPTY)은 관리자의 수동 저장 요청 시 수행한다.
     */
    private StreamDecision handleSeatDeparted(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        Long recordId = parseOptionalPositiveLong(data.path("parking_record_id"));
        Long vehicleId = parseOptionalPositiveLong(data.path("vehicle_id"));
        Long seatId = parseOptionalPositiveLong(data.path("seat_id"));
        Long detectedVideoTimeMs = parseOptionalNonNegativeLong(data.path("detected_video_time_ms"));
        if (detectedVideoTimeMs == null) {
            detectedVideoTimeMs = event.videoTimeMs();
        }
        String analysisVehicleId = extractOptionalText(data, "analysis_vehicle_id");
        String trackId = extractOptionalText(data, "track_id");
        JsonNode confidence = data.path("confidence").isObject() ? data.path("confidence") : null;

        long eventSeq;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.initialValidated) {
                recordFatalFailureLocked(
                        session, "INVALID_EVENT", "initial_validated 이전에 seat_departed를 수신할 수 없습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }

            VehicleTrackState vs = recordId != null
                    ? session.findVehicleByRecordId(recordId)
                    : (seatId != null ? session.findVehicleBySeatId(seatId) : null);
            if (vs != null
                    && (vehicleId == null || vs.vehicleId == vehicleId)
                    && (seatId == null || vs.originalSeatId == seatId)
                    && !vs.departed) {
                vs.departed = true;
                vs.departedSourceSeq = event.seq();
                vs.analysisStatus = RecordStatus.EXITING.name();
                vs.detectedVideoTimeMs = detectedVideoTimeMs;
                if (analysisVehicleId != null) vs.analysisVehicleId = analysisVehicleId;
                if (trackId != null) vs.trackId = trackId;
                if (confidence != null) vs.confidence = confidence;
            }
            eventSeq = session.appendEvent("seat_departed", detectedVideoTimeMs, data);
        }

        try {
            session.timelineWriter.appendEvent(eventSeq, "seat_departed", detectedVideoTimeMs, data);
        } catch (TimelineLimitExceededException limit) {
            recordFatalFailure(session, limit.getCode(), limit.getMessage());
            return StreamDecision.HANDLED_FAILURE;
        } catch (IOException ioError) {
            recordFatalFailure(session, "TIMELINE_WRITE_ERROR", "타임라인 기록에 실패했습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleTrackDisappeared(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        long eventSeq;
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (!session.canAppendEvents(1)) {
                recordFatalFailureLocked(session, "EVENT_LIMIT_EXCEEDED", "세션 이벤트 보관 한도를 초과했습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }
            Long recordId = parseOptionalPositiveLong(data.path("parking_record_id"));
            Long seatId = parseOptionalPositiveLong(data.path("seat_id"));
            VehicleTrackState vs = recordId != null
                    ? session.findVehicleByRecordId(recordId)
                    : (seatId != null ? session.findVehicleBySeatId(seatId) : null);
            if (vs != null) {
                vs.disappeared = true;
                vs.disappearedVideoTimeMs = event.videoTimeMs();
            }
            eventSeq = session.appendEvent("track_disappeared", event.videoTimeMs(), data);
        }
        try {
            session.timelineWriter.appendEvent(eventSeq, "track_disappeared", event.videoTimeMs(), data);
        } catch (IOException | TimelineLimitExceededException ignored) {
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleProgress(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (data.path("total_frames").isIntegralNumber()) {
                session.totalFrames = data.path("total_frames").asInt();
            }
            Long processedMs = parseOptionalNonNegativeLong(data.path("processed_until_ms"));
            if (processedMs != null) {
                session.processedUntilMs = session.processedUntilMs == null
                        ? processedMs
                        : Math.max(session.processedUntilMs, processedMs);
            }
            if (session.canAppendEvents(1)) {
                session.appendEvent("progress", event.videoTimeMs(), data);
            }
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleSourceComplete(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            Long duration = parseOptionalNonNegativeLong(data.path("duration_ms"));
            if (duration != null) {
                session.durationMs = duration;
            }
            session.sourceCompleted = true;
        }
        return StreamDecision.COMPLETED;
    }

    private StreamDecision handlePythonError(ActiveExitSession session, PythonExitEvent event) {
        JsonNode data = event.data();
        String code = extractOptionalText(data, "code");
        String message = extractOptionalText(data, "message");
        if (CODE_INITIAL_STATE_MISMATCH.equals(code)) {
            message = MSG_INITIAL_STATE_MISMATCH;
        }
        if (code == null) code = "PYTHON_ERROR";
        if (message == null) message = "Python 출차 분석 중 오류가 발생했습니다.";
        recordFatalFailure(session, code, message);
        return StreamDecision.HANDLED_FAILURE;
    }

    private StreamDecision handleAuxiliaryEvent(ActiveExitSession session, PythonExitEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (session.canAppendEvents(1)) {
                session.appendEvent(event.type(), event.videoTimeMs(), event.data());
            }
        }
        return StreamDecision.CONTINUE;
    }

    private void recordFatalFailure(ActiveExitSession session, String code, String message) {
        synchronized (session.stateLock) {
            recordFatalFailureLocked(session, code, message);
        }
    }

    private void recordFatalFailureLocked(ActiveExitSession session, String code, String message) {
        if (session.canceled.get() || session.isTerminal()) {
            return;
        }
        session.status = STATUS_FAILED;
        session.fatalErrorCode = code;
        session.fatalErrorMessage = message;
        session.appendEvent("error", null, new ErrorEventData(code, message, true));
    }

    private void finalizeCompletedSession(ActiveExitSession session) {
        long durationMs;
        synchronized (session.stateLock) {
            durationMs = session.durationMs != null ? session.durationMs : session.maxObservedVideoTimeMs;
        }
        try {
            FinalizedTimeline finalized = session.timelineWriter.finalizeAtomically(
                    durationMs, session.initialSnapshot);
            synchronized (capacityLock) {
                trackedDiskBytes.addAndGet(finalized.timelineBytes());
            }
            synchronized (session.stateLock) {
                session.timelineFile = finalized.timelineFile();
                session.timelineSizeBytes = finalized.timelineBytes();
                session.timelineReady = true;
                session.durationMs = durationMs;
                session.status = STATUS_COMPLETED;
                session.finishedInstant = Instant.now();
            }
        } catch (IOException | TimelineLimitExceededException e) {
            recordFatalFailure(session, "TIMELINE_FINALIZE_ERROR", "출차 타임라인 확정에 실패했습니다.");
            finalizeCanceledOrFailedSession(session);
        }
    }

    private void finalizeCanceledOrFailedSession(ActiveExitSession session) {
        synchronized (session.stateLock) {
            if (!session.isTerminal()) {
                session.status = session.canceled.get() ? STATUS_CANCELED : STATUS_FAILED;
            }
            if (session.finishedInstant == null) {
                session.finishedInstant = Instant.now();
            }
        }
    }

    private void emitCompleteIfNeededAndCloseStream(ActiveExitSession session) {
        synchronized (session.stateLock) {
            if (!session.completeEmitted) {
                session.completeEmitted = true;
                String mediaUrl = hasReadableFile(session.mediaFile)
                        ? BASE_PATH + "/sessions/" + session.sessionId + "/media"
                        : null;
                String timelineUrl = session.timelineReady && hasReadableFile(session.timelineFile)
                        ? BASE_PATH + "/sessions/" + session.sessionId + "/timeline"
                        : null;
                session.appendEvent(
                        "complete",
                        session.durationMs,
                        new CompleteEventData(
                                session.status,
                                session.processedFrames,
                                session.processedUntilMs,
                                session.durationMs,
                                session.appliedCount,
                                0,
                                mediaUrl,
                                timelineUrl,
                                session.fatalErrorCode,
                                session.fatalErrorMessage));
            }
        }
        session.markStreamDone();
    }

    private SessionStatusResponse buildSessionStatusResponse(ActiveExitSession session) {
        synchronized (session.stateLock) {
            String mediaUrl = hasReadableFile(session.mediaFile)
                    ? BASE_PATH + "/sessions/" + session.sessionId + "/media"
                    : null;
            String timelineUrl = session.timelineReady && hasReadableFile(session.timelineFile)
                    ? BASE_PATH + "/sessions/" + session.sessionId + "/timeline"
                    : null;
            List<VehicleAnalysisResult> vehicles = new ArrayList<>(session.vehiclesByRecordId.size());
            for (VehicleTrackState vs : session.vehiclesByRecordId.values()) {
                vehicles.add(vs.toDto());
            }
            SessionErrorInfo error = session.fatalErrorCode == null
                    ? null
                    : new SessionErrorInfo(session.fatalErrorCode, session.fatalErrorMessage);
            return new SessionStatusResponse(
                    session.sessionId,
                    session.status,
                    session.branchId,
                    session.floorId,
                    session.zoneId,
                    session.zoneName,
                    mediaUrl,
                    timelineUrl,
                    session.initialSnapshot,
                    new SessionProgressInfo(
                            session.processedFrames,
                            session.totalFrames,
                            session.processedUntilMs,
                            session.durationMs,
                            session.getLastEventSeq()),
                    List.copyOf(vehicles),
                    List.copyOf(session.applyLogs),
                    error);
        }
    }

    private void streamInMemorySessionEvents(
            ActiveExitSession session, long afterSeq, HttpServletResponse response) {
        long cursor = afterSeq;
        while (!shuttingDown.get()) {
            List<ReactEventEnvelope> batch = new ArrayList<>();
            boolean done;
            synchronized (session.eventLogLock) {
                for (ReactEventEnvelope env : session.eventLog) {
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
                return;
            }

            if (done) {
                return;
            }
        }
    }

    private ActiveExitSession requireOwnedSession(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            persistenceService.verifyAdmin(loginUser);
            throw WookExitException.sessionNotFound();
        }
        ActiveExitSession session = sessions.get(sessionId);
        if (session == null) {
            persistenceService.verifyAdmin(loginUser);
            throw WookExitException.sessionNotFound();
        }
        persistenceService.verifyAdminSessionOwnership(loginUser, session.ownerAdminId, session.branchId);
        return session;
    }

    private WookAnalysisVideoExportService requireExportService() {
        WookAnalysisVideoExportService exportService = exportServiceProvider.getIfAvailable();
        if (exportService == null) {
            throw WookExitException.serviceUnavailable(
                    "EXPORT_SERVICE_UNAVAILABLE", "분석 영상 생성 서비스가 활성화되어 있지 않습니다.");
        }
        return exportService;
    }

    private AuthorizedAdminBranch resolveExportOwner(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            persistenceService.verifyAdmin(loginUser);
            throw WookExitException.sessionNotFound();
        }
        ActiveExitSession session = sessions.get(sessionId);
        if (session != null) {
            persistenceService.verifyAdminSessionOwnership(loginUser, session.ownerAdminId, session.branchId);
            return new AuthorizedAdminBranch(session.ownerAdminId, session.branchId);
        }
        return persistenceService.resolveAuthorizedAdmin(loginUser, null);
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
        for (ActiveExitSession session : List.copyOf(sessions.values())) {
            boolean expired;
            synchronized (session.stateLock) {
                if (session.workerRunning.get() || !session.isTerminal() || session.finishedInstant == null
                        || session.activeSubscribers.get() > 0
                        || session.activeMediaReaders.get() > 0
                        || session.activeTimelineReaders.get() > 0) {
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
        List<ActiveExitSession> candidates = new ArrayList<>();
        for (ActiveExitSession s : sessions.values()) {
            if (s.sessionId.equals(protectedSessionId)) continue;
            synchronized (s.stateLock) {
                if (!s.workerRunning.get() && s.isTerminal()
                        && s.activeSubscribers.get() == 0
                        && s.activeMediaReaders.get() == 0
                        && s.activeTimelineReaders.get() == 0) {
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
        List<ActiveExitSession> candidates = new ArrayList<>();
        for (ActiveExitSession s : sessions.values()) {
            if (s.sessionId.equals(protectedSessionId)) continue;
            synchronized (s.stateLock) {
                if (!s.workerRunning.get() && s.isTerminal()
                        && s.activeSubscribers.get() == 0
                        && s.activeMediaReaders.get() == 0
                        && s.activeTimelineReaders.get() == 0) {
                    candidates.add(s);
                }
            }
        }
        candidates.sort(Comparator.comparing(s -> s.finishedInstant == null ? Instant.EPOCH : s.finishedInstant));
        for (ActiveExitSession c : candidates) {
            if (trackedDiskBytes.get() <= targetBytes) break;
            evictSessionLocked(c);
        }
    }

    private void evictSessionLocked(ActiveExitSession session) {
        synchronized (session.stateLock) {
            if (session.retired) return;
            session.retired = true;
        }
        sessions.remove(session.sessionId, session);
        latestByOwner.remove(new AdminBranchKey(session.ownerAdminId, session.branchId), session);
        deleteSessionFiles(session);
        WookAnalysisVideoExportService exportService = exportServiceProvider.getIfAvailable();
        if (exportService != null) {
            exportService.expireSessionExports(WookAnalysisVideoExportService.TYPE_EXIT, session.sessionId);
        }
    }

    private void deleteSessionFiles(ActiveExitSession session) {
        Path media;
        Path timeline;
        synchronized (session.stateLock) {
            media = session.mediaFile;
            timeline = session.timelineFile;
            session.mediaFile = null;
            session.timelineFile = null;
            session.timelineReady = false;
        }
        long freed = 0L;
        if (media != null) freed += WookExitStorageService.deleteAndMeasureFreedBytes(media);
        if (timeline != null) freed += WookExitStorageService.deleteAndMeasureFreedBytes(timeline);
        if (freed > 0L) {
            final long f = freed;
            trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - f));
        }
    }

    private boolean tryAcquireActiveSlot() {
        while (true) {
            int current = activeSessionCount.get();
            if (current >= maxActiveSessions) return false;
            if (activeSessionCount.compareAndSet(current, current + 1)) return true;
        }
    }

    private void releaseActiveSlotOnce(ActiveExitSession session) {
        if (session.slotReleased.compareAndSet(false, true)) {
            activeSessionCount.decrementAndGet();
        }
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
        if (pts != null) return pts;
        return fallbackVideoTimeMs != null ? fallbackVideoTimeMs : 0L;
    }

    private static String extractOptionalText(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        String text = value.asString("").trim();
        return text.isEmpty() ? null : text;
    }

    private static Long parseOptionalPositiveLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (node.isIntegralNumber()) {
            long val = node.asLong();
            return val > 0L ? val : null;
        }
        return null;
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
        long departedSourceSeq;
        Long detectedVideoTimeMs;
        boolean disappeared;
        Long disappearedVideoTimeMs;
        JsonNode confidence;
        String applyEventId;
        String applyStatus;
        Integer applyVersion;
        ApplyLogItem savedLogItem;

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
        final String zoneName;
        final ExitContext initialSnapshot;
        final String exitContextJson;
        final String mediaFilename;
        final MediaType mediaType;
        final TimelineWriter timelineWriter;
        final int maxEventsPerSession;

        final Object stateLock = new Object();
        final Object saveLock = new Object();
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
        final Map<Long, VehicleTrackState> vehiclesByRecordId = new LinkedHashMap<>();
        final Map<Long, VehicleTrackState> vehiclesBySeatId = new LinkedHashMap<>();
        final List<ApplyLogItem> applyLogs = new ArrayList<>();

        volatile Future<?> workerFuture;
        StreamHandle activeStreamHandle;

        Path mediaFile;
        long mediaSizeBytes;
        Path timelineFile;
        long timelineSizeBytes;
        boolean timelineReady;
        boolean retired;

        String status = STATUS_VALIDATING;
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
            this.zoneName = snapshot.zoneName();
            this.initialSnapshot = snapshot.exitContext();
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
            return STATUS_COMPLETED.equals(status) || STATUS_FAILED.equals(status) || STATUS_CANCELED.equals(status);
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

        VehicleTrackState findVehicleByRecordId(Long recordId) {
            return recordId == null ? null : vehiclesByRecordId.get(recordId);
        }

        VehicleTrackState findVehicleBySeatId(Long seatId) {
            return seatId == null ? null : vehiclesBySeatId.get(seatId);
        }
    }
}
