package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportAcceptedResponse;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportStatusResponse;
import com.example.chagok.admin.model.entity.WookAnalysisVideoExportEntity;
import com.example.chagok.admin.service.WookAnalysisVideoExportService.ExportSourceRequest;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.ConfidenceSnapshot;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.ErrorEventData;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.MatchResultData;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.ParkingContext;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.ReactEventEnvelope;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionCompleteData;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionErrorInfo;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionStartedData;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.VehicleDirectSaveRequest;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.VehicleDirectSaveResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.VehicleResultRow;
import com.example.chagok.admin.service.WookLiveAnalysisSaveService.DirectSaveCommand;
import com.example.chagok.admin.service.WookLiveAnalysisStorageService.FinalizedTimeline;
import com.example.chagok.admin.service.WookLiveAnalysisStorageService.StoredFile;
import com.example.chagok.admin.service.WookLiveAnalysisStorageService.TimelineLimitExceededException;
import com.example.chagok.admin.service.WookLiveAnalysisStorageService.TimelineWriter;
import com.example.chagok.admin.service.WookLivePythonClient.OutcomeStatus;
import com.example.chagok.admin.service.WookLivePythonClient.PythonNdjsonEvent;
import com.example.chagok.admin.service.WookLivePythonClient.StreamDecision;
import com.example.chagok.admin.service.WookLivePythonClient.StreamHandle;
import com.example.chagok.admin.service.WookLivePythonClient.StreamOutcome;
import com.example.chagok.admin.service.WookLiveZoneContextService.AuthorizedAdminBranch;
import com.example.chagok.admin.service.WookLiveZoneContextService.AuthorizedLiveZoneContext;
import com.example.chagok.config.jwt.LoginUser;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class WookLiveAnalysisService {

    public static final String BASE_PATH = "/api/admin/wook-live-analysis/v1";
    private static final long SUBSCRIBER_WAIT_MS = 5_000L;
    private static final Set<String> VALID_PARKING_STATUSES = Set.of("NOT_PARKED", "PARKED", "WRONG_PARKING");

    private final WookLiveZoneContextService zoneContextService;
    private final WookLivePythonClient pythonClient;
    private final WookLiveAnalysisStorageService storageService;
    private final WookLiveAnalysisSaveService saveService;
    private final ObjectProvider<WookAnalysisVideoExportService> exportServiceProvider;
    private final JsonMapper jsonMapper;
    private final ObjectWriter eventWriter;

    private final int maxActiveSessions;
    private final int maxStoredSessions;
    private final int maxEventsPerSession;
    private final int maxPlateQueueSize;
    private final int maxVehiclesPerSession;
    private final int maxSeenSeqsPerSource;
    private final int maxSubscribersPerSession;
    private final Duration completedSessionTtl;
    private final Duration finishedSessionTtl;

    private final ExecutorService sessionExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, WookLiveSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<AdminBranchKey, WookLiveSession> latestByOwner = new ConcurrentHashMap<>();
    private final Object sessionCapacityLock = new Object();
    private final AtomicInteger activeSessionCount = new AtomicInteger(0);
    private final AtomicLong totalStorageDiskBytes = new AtomicLong(0L);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookLiveAnalysisService(
            WookLiveZoneContextService zoneContextService,
            WookLivePythonClient pythonClient,
            WookLiveAnalysisStorageService storageService,
            WookLiveAnalysisSaveService saveService,
            ObjectProvider<WookAnalysisVideoExportService> exportServiceProvider,
            JsonMapper jsonMapper,
            @Value("${app.wook-live.max-active-sessions:4}") int maxActiveSessions,
            @Value("${app.wook-live.max-stored-sessions:50}") int maxStoredSessions,
            @Value("${app.wook-live.max-events-per-session:20000}") int maxEventsPerSession,
            @Value("${app.wook-live.max-plate-queue-size:1000}") int maxPlateQueueSize,
            @Value("${app.wook-live.max-vehicles-per-session:1000}") int maxVehiclesPerSession,
            @Value("${app.wook-live.max-seen-seqs-per-source:40000}") int maxSeenSeqsPerSource,
            @Value("${app.wook-live.max-subscribers-per-session:8}") int maxSubscribersPerSession,
            @Value("${app.wook-live.completed-session-ttl:PT30M}") String completedSessionTtl,
            @Value("${app.wook-live.finished-session-ttl:PT15M}") String finishedSessionTtl,
            @Value("${app.wook-live.cleanup-interval:PT1M}") String cleanupInterval) {
        this.zoneContextService = zoneContextService;
        this.pythonClient = pythonClient;
        this.storageService = storageService;
        this.saveService = saveService;
        this.exportServiceProvider = exportServiceProvider;
        this.jsonMapper = jsonMapper;
        this.eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        this.maxStoredSessions = Math.max(this.maxActiveSessions, maxStoredSessions);
        this.maxEventsPerSession = Math.max(4, maxEventsPerSession);
        this.maxPlateQueueSize = Math.max(1, maxPlateQueueSize);
        this.maxVehiclesPerSession = Math.max(1, maxVehiclesPerSession);
        this.maxSeenSeqsPerSource = Math.max(this.maxEventsPerSession, maxSeenSeqsPerSource);
        this.maxSubscribersPerSession = Math.max(1, maxSubscribersPerSession);
        this.completedSessionTtl = Duration.parse(completedSessionTtl);
        this.finishedSessionTtl = Duration.parse(finishedSessionTtl);

        this.sessionExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions, daemonThreadFactory("wook-live-session-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("wook-live-cleanup-"));

        long cleanupPeriodMs = Math.max(1_000L, Duration.parse(cleanupInterval).toMillis());
        this.cleanupExecutor.scheduleWithFixedDelay(
                this::cleanupExpiredSessionsSafe,
                cleanupPeriodMs,
                cleanupPeriodMs,
                TimeUnit.MILLISECONDS);
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            MultipartFile plateVideo,
            MultipartFile parkingVideo,
            Long zoneId) {
        if (shuttingDown.get()) {
            throw WookLiveAnalysisException.serviceUnavailable("SERVER_SHUTTING_DOWN", "서버가 종료 중입니다.");
        }

        zoneContextService.verifyAdmin(loginUser);

        if (plateVideo == null || plateVideo.isEmpty() || parkingVideo == null || parkingVideo.isEmpty()) {
            throw WookLiveAnalysisException.badRequest(
                    "INVALID_VIDEO_FILES", "번호판 영상과 주차 영상 파일이 모두 필요합니다.");
        }

        AuthorizedLiveZoneContext zoneContext = zoneContextService.loadAuthorizedZoneContext(loginUser, zoneId);
        String parkingContextJson = writeJson(zoneContext.parkingContext());

        synchronized (sessionCapacityLock) {
            cleanupExpiredSessions();
            if (sessions.size() >= maxStoredSessions) {
                evictOldestIdleFinishedSessions(sessions.size() - maxStoredSessions + 1, null);
            }
            if (sessions.size() >= maxStoredSessions) {
                throw WookLiveAnalysisException.tooManyRequests(
                        "SESSION_STORE_FULL", "실시간 분석 세션 보관 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.");
            }
            long maxDisk = storageService.getMaxStorageDiskBytes();
            if (totalStorageDiskBytes.get() >= maxDisk) {
                reclaimStorageDiskSpace(maxDisk - 1L, null);
            }
            if (totalStorageDiskBytes.get() >= maxDisk) {
                throw WookLiveAnalysisException.insufficientStorage(
                        "STORAGE_LIMIT_EXCEEDED", "실시간 분석 미디어·타임라인 디스크 보관 한도에 도달했습니다.");
            }
            if (!tryAcquireActiveSlot()) {
                throw WookLiveAnalysisException.tooManyRequests(
                        "CONCURRENCY_LIMIT_EXCEEDED", "동시 실시간 분석 작업 한도를 초과했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        String sessionId = UUID.randomUUID().toString();
        StoredFile plateTemp = null;
        StoredFile parkingMedia = null;
        boolean parkingMediaReserved = false;
        TimelineWriter timelineWriter = null;
        WookLiveSession session = null;
        boolean submitted = false;
        try {
            // 입력 임시 파일(번호판)과 재생용 미디어(주차 원본)의 디렉터리·수명을 분리한다.
            plateTemp = storageService.savePlateTempFile(sessionId, plateVideo);
            parkingMedia = storageService.saveParkingMediaFile(sessionId, parkingVideo);

            synchronized (sessionCapacityLock) {
                long maxDisk = storageService.getMaxStorageDiskBytes();
                long targetBeforeAdd = maxDisk - parkingMedia.sizeBytes();
                if (totalStorageDiskBytes.get() > targetBeforeAdd) {
                    reclaimStorageDiskSpace(targetBeforeAdd, sessionId);
                }
                if (totalStorageDiskBytes.get() + parkingMedia.sizeBytes() > maxDisk) {
                    throw WookLiveAnalysisException.insufficientStorage(
                            "STORAGE_LIMIT_EXCEEDED", "실시간 분석 디스크 보관 한도를 초과했습니다.");
                }
                totalStorageDiskBytes.addAndGet(parkingMedia.sizeBytes());
                parkingMediaReserved = true;
            }

            timelineWriter = storageService.openTimelineWriter(sessionId);

            String plateFilename = safeFilename(plateVideo.getOriginalFilename(), "plate.mp4");
            String parkingFilename = safeFilename(parkingVideo.getOriginalFilename(), "parking.mp4");
            MediaType plateMediaType = MediaTypeFactory.getMediaType(plateFilename)
                    .orElse(MediaType.APPLICATION_OCTET_STREAM);
            MediaType parkingMediaType = MediaTypeFactory.getMediaType(parkingFilename)
                    .orElse(MediaType.parseMediaType("video/mp4"));

            session = new WookLiveSession(
                    sessionId,
                    zoneContext,
                    parkingContextJson,
                    plateTemp.path(),
                    plateFilename,
                    plateMediaType,
                    parkingMedia.path(),
                    parkingMedia.sizeBytes(),
                    parkingFilename,
                    parkingMediaType,
                    timelineWriter,
                    maxEventsPerSession,
                    maxPlateQueueSize);

            synchronized (session.stateLock) {
                session.appendNonTerminalEvent(
                        "spring",
                        "session_started",
                        null,
                        new SessionStartedData(
                                zoneContext.zoneId(),
                                zoneContext.branchId(),
                                zoneContext.seatNosById().size(),
                                "ACCEPTED"));
            }

            sessions.put(sessionId, session);
            latestByOwner.put(new AdminBranchKey(zoneContext.adminId(), zoneContext.branchId()), session);

            WookLiveSession taskSession = session;
            session.workerFuture = sessionExecutor.submit(() -> runSession(taskSession));
            submitted = true;

            return new SessionAcceptedResponse(sessionId, "ACCEPTED");
        } catch (WookLiveAnalysisException e) {
            throw e;
        } catch (IOException e) {
            throw new WookLiveAnalysisException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "TEMP_FILE_ERROR",
                    "업로드 영상을 임시 저장하지 못했습니다.");
        } finally {
            if (!submitted) {
                if (session != null) {
                    sessions.remove(session.sessionId, session);
                    latestByOwner.remove(new AdminBranchKey(session.ownerAdminId, session.branchId), session);
                    releaseActiveSlotOnce(session);
                    releaseSessionStorageAndCleanup(session, true);
                } else {
                    activeSessionCount.decrementAndGet();
                    if (timelineWriter != null) {
                        timelineWriter.closeAndCleanupStaging();
                    }
                    if (plateTemp != null) {
                        WookLiveAnalysisStorageService.deleteQuietly(plateTemp.path());
                    }
                    if (parkingMedia != null) {
                        WookLiveAnalysisStorageService.deleteQuietly(parkingMedia.path());
                        if (parkingMediaReserved) {
                            totalStorageDiskBytes.addAndGet(-parkingMedia.sizeBytes());
                        }
                    }
                }
            }
        }
    }

    public Optional<SessionStatusResponse> getLatestSession(LoginUser loginUser, Long branchId) {
        AuthorizedAdminBranch auth = zoneContextService.resolveAuthorizedAdmin(loginUser, branchId);
        WookLiveSession session = latestByOwner.get(new AdminBranchKey(auth.adminId(), auth.branchId()));
        if (session == null) {
            return Optional.empty();
        }
        synchronized (session.stateLock) {
            if (session.retired || session.canceled.get()) {
                return Optional.empty();
            }
        }
        return Optional.of(buildSessionStatusResponse(session));
    }

    public SessionStatusResponse getSessionStatus(LoginUser loginUser, String sessionId) {
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveAnalysisException.sessionNotFound();
            }
        }
        return buildSessionStatusResponse(session);
    }

    public void streamParkingMedia(
            LoginUser loginUser,
            String sessionId,
            String rangeHeader,
            boolean headOnly,
            HttpServletRequest request,
            HttpServletResponse response) {
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);

        Path mediaFile;
        MediaType mediaType;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveAnalysisException.sessionNotFound();
            }
            if (!"COMPLETED".equals(session.status) || !session.mediaReady) {
                throw WookLiveAnalysisException.conflict(
                        "LIVE_MEDIA_NOT_READY", "분석이 완료(COMPLETED)된 뒤에만 재생 미디어를 조회할 수 있습니다.");
            }
            mediaFile = session.parkingMediaFile;
            mediaType = session.parkingMediaType;
            session.activeMediaReaders.incrementAndGet();
        }

        try {
            storageService.streamParkingMedia(
                    mediaFile, mediaType, rangeHeader, headOnly, sessionId, request, response);
        } finally {
            session.activeMediaReaders.decrementAndGet();
        }
    }

    public void streamTimeline(
            LoginUser loginUser,
            String sessionId,
            HttpServletResponse response) {
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);

        Path timelineFile;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveAnalysisException.sessionNotFound();
            }
            if (!"COMPLETED".equals(session.status) || !session.timelineReady || session.timelineFile == null) {
                throw WookLiveAnalysisException.conflict(
                        "LIVE_TIMELINE_NOT_READY", "분석이 완료(COMPLETED)된 뒤에만 타임라인을 조회할 수 있습니다.");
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

    public ExportAcceptedResponse createExport(LoginUser loginUser, String sessionId) {
        WookAnalysisVideoExportService exportService = requireExportService();
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);

        Path mediaFile;
        String mediaFilename;
        MediaType mediaType;
        Path timelineFile;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveAnalysisException.sessionNotFound();
            }
            if (!"COMPLETED".equals(session.status)) {
                throw WookLiveAnalysisException.conflict(
                        "SESSION_NOT_COMPLETED",
                        "전체 분석이 완료(COMPLETED)된 세션에서만 분석 영상을 생성할 수 있습니다.");
            }
            if (!session.mediaReady
                    || !session.timelineReady
                    || session.parkingMediaFile == null
                    || session.timelineFile == null) {
                throw WookLiveAnalysisException.conflict(
                        "EXPORT_SOURCE_NOT_READY",
                        "분석 영상 생성에 필요한 원본 영상 또는 확정된 타임라인을 사용할 수 없습니다.");
            }
            mediaFile = session.parkingMediaFile;
            mediaFilename = session.parkingFilename;
            mediaType = session.parkingMediaType;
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
                WookAnalysisVideoExportEntity.TYPE_ENTRY,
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
                WookAnalysisVideoExportEntity.TYPE_ENTRY,
                sessionId,
                exportId,
                BASE_PATH,
                owner.adminId(),
                owner.branchId());
    }

    public void downloadExport(
            LoginUser loginUser,
            String sessionId,
            String exportId,
            HttpServletResponse response) {
        WookAnalysisVideoExportService exportService = requireExportService();
        AuthorizedAdminBranch owner = resolveExportOwner(loginUser, sessionId);
        exportService.downloadExport(
                WookAnalysisVideoExportEntity.TYPE_ENTRY,
                sessionId,
                exportId,
                owner.adminId(),
                owner.branchId(),
                response);
    }

    private WookAnalysisVideoExportService requireExportService() {
        WookAnalysisVideoExportService exportService = exportServiceProvider.getIfAvailable();
        if (exportService == null) {
            throw WookLiveAnalysisException.serviceUnavailable(
                    "EXPORT_SERVICE_UNAVAILABLE", "분석 영상 생성 서비스가 활성화되어 있지 않습니다.");
        }
        return exportService;
    }

    private AuthorizedAdminBranch resolveExportOwner(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            zoneContextService.verifyAdmin(loginUser);
            throw WookLiveAnalysisException.sessionNotFound();
        }
        WookLiveSession session = sessions.get(sessionId);
        if (session != null) {
            zoneContextService.verifyAdminSessionOwnership(loginUser, session.ownerAdminId, session.branchId);
            return new AuthorizedAdminBranch(session.ownerAdminId, session.branchId);
        }
        return zoneContextService.resolveAuthorizedAdmin(loginUser, null);
    }

    public VehicleDirectSaveResponse saveVehicle(
            LoginUser loginUser,
            String sessionId,
            String analysisVehicleId,
            VehicleDirectSaveRequest request) {
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);

        if (request == null) {
            throw WookLiveAnalysisException.badRequest("INVALID_REQUEST", "저장 요청 본문이 필요합니다.");
        }
        String requestId = parseUuid(request.requestId(), "request_id");
        if (request.expectedVersion() == null || request.expectedVersion() < 1) {
            throw WookLiveAnalysisException.badRequest(
                    "INVALID_EXPECTED_VERSION", "expected_version은 1 이상의 정수여야 합니다.");
        }
        int expectedVersion = request.expectedVersion();
        String normalizedPlate = validateAndNormalizePlate(request.plateNumber());
        Long targetSeatId = request.seatId();
        if (targetSeatId == null || targetSeatId <= 0L) {
            throw WookLiveAnalysisException.badRequest("INVALID_SEAT_ID", "유효한 seat_id가 필요합니다.");
        }
        LocalDateTime entryTime = request.entryTime();
        if (entryTime == null) {
            throw WookLiveAnalysisException.badRequest("INVALID_ENTRY_TIME", "실제 입차 시각(entry_time)이 필요합니다.");
        }

        String requestHash = sha256(analysisVehicleId + "|" + expectedVersion + "|" + normalizedPlate
                + "|" + targetSeatId + "|" + entryTime);

        synchronized (session.saveLock) {
            // 1) request_id 기반 멱등 처리 및 상이 내용 충돌 차단
            SavedRequestRecord existingRequest = session.saveRequestsById.get(requestId);
            if (existingRequest != null) {
                if (!existingRequest.requestHash().equals(requestHash)) {
                    throw WookLiveAnalysisException.conflict(
                            "REQUEST_ID_CONFLICT", "같은 request_id로 서로 다른 저장 요청을 보낼 수 없습니다.");
                }
                return existingRequest.response();
            }

            // 2) 완료 세션·실제 차량·버전·정상 단일 주차 결과·구역/활성 주차면 검증
            synchronized (session.stateLock) {
                if (session.retired) {
                    throw WookLiveAnalysisException.sessionNotFound();
                }
                if (!"COMPLETED".equals(session.status)) {
                    throw WookLiveAnalysisException.conflict(
                            "SESSION_NOT_COMPLETED", "완료(COMPLETED)된 분석 세션의 차량 결과만 저장할 수 있습니다.");
                }
                WookLiveVehicleBinding vehicle = session.vehiclesById.get(analysisVehicleId);
                if (vehicle == null) {
                    throw WookLiveAnalysisException.notFound(
                            "ANALYSIS_VEHICLE_NOT_FOUND", "해당 세션에서 분석 차량 결과를 찾을 수 없습니다.");
                }
                if (vehicle.version != expectedVersion) {
                    throw new WookLiveAnalysisException(
                            HttpStatus.CONFLICT,
                            "STALE_VEHICLE_VERSION",
                            "차량 상태 버전이 변경되었습니다. 최신 상태를 확인한 뒤 다시 시도해 주세요.",
                            session.sessionId,
                            Map.of("expected_version", expectedVersion, "current_version", vehicle.version));
                }
                if (vehicle.savedRecord != null) {
                    throw WookLiveAnalysisException.conflict(
                            "VEHICLE_ALREADY_SAVED", "이미 저장된 분석 차량입니다. 중복 저장할 수 없습니다.");
                }
                if (!"PARKED".equals(vehicle.latestParkingStatus)) {
                    throw WookLiveAnalysisException.unprocessable(
                            "SAVE_PRECONDITION_FAILED",
                            "정상 주차(PARKED) 상태의 차량만 저장할 수 있습니다.");
                }
                if (vehicle.latestSeatIds == null || vehicle.latestSeatIds.size() != 1) {
                    throw WookLiveAnalysisException.unprocessable(
                            "SAVE_PRECONDITION_FAILED",
                            "단일 주차면이 확정된 정상 주차 차량만 저장할 수 있습니다.");
                }
                if (!session.zoneSeatNosById.containsKey(targetSeatId)) {
                    throw WookLiveAnalysisException.unprocessable(
                            "INVALID_SEAT", "선택한 주차면이 세션의 실제 구역에 속하지 않습니다.");
                }
                if (!session.activeSeatIds.contains(targetSeatId)) {
                    throw WookLiveAnalysisException.unprocessable(
                            "INACTIVE_SEAT", "비활성화된 주차면에는 저장할 수 없습니다.");
                }
            }

            // 3) DB 트랜잭션 안에서 점유·미출차·차량 기존 주차 재검사 후 저장 + 알림 발행
            ParkingRecordDto savedRecord;
            try {
                savedRecord = saveService.saveDirectParking(new DirectSaveCommand(
                        session.branchId,
                        session.floorId,
                        session.zoneId,
                        targetSeatId,
                        normalizedPlate,
                        entryTime));
            } catch (DataIntegrityViolationException conflict) {
                throw saveService.classifySaveConflict(targetSeatId, normalizedPlate);
            }

            // 4) DB 커밋이 실제로 완료된 뒤에만 세션 내 저장 상태와 버전을 반영한다.
            //    원본 AI 판정(plate, ocrStatus, parkingStatus, seatIds, seatNos)과 타임라인은 변경하지 않는다.
            synchronized (session.stateLock) {
                WookLiveVehicleBinding vehicle = session.vehiclesById.get(analysisVehicleId);
                vehicle.version++;
                vehicle.savedRecord = savedRecord;
                vehicle.savedPlateNumber = normalizedPlate;
                vehicle.savedSeatId = targetSeatId;
                vehicle.savedEntryTime = entryTime;

                VehicleDirectSaveResponse response = new VehicleDirectSaveResponse(
                        session.sessionId,
                        analysisVehicleId,
                        vehicle.version,
                        savedRecord);
                session.saveRequestsById.put(requestId, new SavedRequestRecord(requestHash, response));
                return response;
            }
        }
    }

    public void streamEvents(
            LoginUser loginUser,
            String sessionId,
            long afterSeq,
            HttpServletResponse response) {
        if (afterSeq < 0) {
            throw WookLiveAnalysisException.badRequest("INVALID_AFTER_SEQ", "after_seq는 0 이상이어야 합니다.");
        }
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);

        if (!session.tryAcquireSubscriber(maxSubscribersPerSession)) {
            throw WookLiveAnalysisException.tooManyRequests(
                    "TOO_MANY_SUBSCRIBERS", "동일 세션의 동시 이벤트 구독 한도를 초과했습니다.");
        }

        try {
            synchronized (session.eventLogLock) {
                if (session.retired) {
                    throw WookLiveAnalysisException.sessionNotFound();
                }
            }

            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/x-ndjson;charset=UTF-8");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
            response.setHeader("X-Accel-Buffering", "no");
            try {
                response.flushBuffer();
            } catch (IOException clientDisconnected) {
                return;
            }

            streamSessionEvents(session, afterSeq, response);
        } finally {
            session.activeSubscribers.decrementAndGet();
        }
    }

    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        WookLiveSession session = requireOwnedSession(loginUser, sessionId);

        boolean performedCancel = false;
        String resultingStatus;
        StreamHandle handleToAbort = null;

        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveAnalysisException.sessionNotFound();
            }
            if (session.canceled.get()) {
                return new SessionCancelResponse(session.sessionId, "CANCELED");
            }
            if (session.isFinished()) {
                return new SessionCancelResponse(session.sessionId, session.status);
            }

            session.canceled.set(true);
            session.status = "CANCELED";
            session.stage = "CANCELED";
            session.mediaReady = false;
            session.timelineReady = false;
            session.mediaUrl = null;
            session.timelineUrl = null;
            handleToAbort = session.activeStreamHandle;
            SessionCompleteData completeData = session.buildCompleteData();
            session.plateQueue.clearOnCancel();
            session.appendTerminalEvent("spring", "complete", null, completeData, true);
            latestByOwner.remove(new AdminBranchKey(session.ownerAdminId, session.branchId), session);
            releaseActiveSlotOnce(session);
            performedCancel = true;
            resultingStatus = session.status;
        }

        if (performedCancel) {
            if (handleToAbort != null) {
                handleToAbort.abort();
            }
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            releaseSessionStorageAndCleanup(session, true);
        }

        return new SessionCancelResponse(session.sessionId, resultingStatus);
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        cleanupExecutor.shutdownNow();
        for (WookLiveSession session : sessions.values()) {
            session.canceled.set(true);
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            session.ensureFinished();
            releaseSessionStorageAndCleanup(session, true);
        }
        sessions.clear();
        latestByOwner.clear();
        sessionExecutor.shutdownNow();
    }

    // 테스트 검증용 패키지 전용 조회
    WookLiveVehicleBinding findVehicleBindingForTest(String sessionId, String analysisVehicleId) {
        WookLiveSession session = sessions.get(sessionId);
        if (session == null) {
            return null;
        }
        synchronized (session.stateLock) {
            return session.vehiclesById.get(analysisVehicleId);
        }
    }

    private SessionStatusResponse buildSessionStatusResponse(WookLiveSession session) {
        String status;
        String stage;
        boolean plateCompleted;
        boolean parkingCompleted;
        int plateCount;
        int queueTotal;
        int queueConsumed;
        int matchedCount;
        int ocrErrorCount;
        int queueEmptyCount;
        int processedFrames;
        Long processedUntilMs;
        long lastEventSeq;
        Long durationMs;
        String mediaUrl;
        String timelineUrl;
        SessionErrorInfo errorInfo;
        List<VehicleRowSnapshot> rawRows;
        boolean needOccupancyLookup = false;

        synchronized (session.stateLock) {
            status = session.status;
            stage = session.stage;
            plateCompleted = session.plateCompleted;
            parkingCompleted = session.parkingCompleted;
            plateCount = session.plateQueue.totalCount();
            queueTotal = session.plateQueue.totalCount();
            queueConsumed = session.plateQueue.consumedCount();
            matchedCount = session.matchedCount;
            ocrErrorCount = session.ocrErrorCount;
            queueEmptyCount = session.queueEmptyCount;
            processedFrames = session.processedFrames;
            processedUntilMs = session.processedUntilMs;
            synchronized (session.eventLogLock) {
                lastEventSeq = session.lastEventSeq;
            }
            durationMs = "COMPLETED".equals(status) ? session.durationMs : null;
            mediaUrl = "COMPLETED".equals(status) ? session.mediaUrl : null;
            timelineUrl = "COMPLETED".equals(status) ? session.timelineUrl : null;
            errorInfo = session.fatalErrorCode == null
                    ? null
                    : new SessionErrorInfo(session.fatalErrorCode, session.fatalErrorMessage);

            rawRows = new ArrayList<>(session.vehiclesById.size());
            for (WookLiveVehicleBinding b : session.vehiclesById.values()) {
                VehicleRowSnapshot snap = b.snapshot();
                rawRows.add(snap);
                if ("COMPLETED".equals(status)
                        && snap.savedRecord() == null
                        && "PARKED".equals(snap.parkingStatus())
                        && snap.seatIds().size() == 1
                        && session.activeSeatIds.contains(snap.seatIds().get(0))) {
                    needOccupancyLookup = true;
                }
            }
        }

        Set<Long> occupiedSeatIds = needOccupancyLookup
                ? saveService.findOccupiedSeatIds(session.zoneId)
                : Set.of();

        List<VehicleResultRow> rows = new ArrayList<>(rawRows.size());
        for (VehicleRowSnapshot row : rawRows) {
            boolean saved = row.savedRecord() != null;
            boolean saveable;
            String blockReason;

            if (saved) {
                saveable = false;
                blockReason = null;
            } else if (!"COMPLETED".equals(status)) {
                saveable = false;
                blockReason = "분석이 완료된 세션에서만 저장할 수 있습니다.";
            } else if (!"PARKED".equals(row.parkingStatus())) {
                saveable = false;
                blockReason = "정상 주차(PARKED) 상태의 차량만 저장할 수 있습니다.";
            } else if (row.seatIds().size() != 1) {
                saveable = false;
                blockReason = "단일 주차면이 확정된 정상 주차 차량만 저장할 수 있습니다.";
            } else {
                Long seatId = row.seatIds().get(0);
                if (!session.zoneSeatNosById.containsKey(seatId)) {
                    saveable = false;
                    blockReason = "세션 구역에 속하지 않은 주차면입니다.";
                } else if (!session.activeSeatIds.contains(seatId)) {
                    saveable = false;
                    blockReason = "비활성화된 주차면에는 저장할 수 없습니다.";
                } else if (occupiedSeatIds.contains(seatId)) {
                    saveable = false;
                    blockReason = "이미 점유 중인 주차면입니다.";
                } else {
                    saveable = true;
                    blockReason = null;
                }
            }

            rows.add(new VehicleResultRow(
                    row.analysisVehicleId(),
                    row.initialTrackId(),
                    row.latestTrackId(),
                    row.entryOrder(),
                    row.enteredVideoTimeMs(),
                    row.detectionId(),
                    row.plate(),
                    row.ocrStatus(),
                    row.matchStatus(),
                    row.parkingStatus(),
                    row.seatIds(),
                    row.seatNos(),
                    row.confidence(),
                    row.version(),
                    saveable,
                    blockReason,
                    saved,
                    row.savedRecord(),
                    row.savedPlateNumber(),
                    row.savedSeatId(),
                    row.savedEntryTime()));
        }

        return new SessionStatusResponse(
                session.sessionId,
                status,
                stage,
                session.branchId,
                session.floorId,
                session.zoneId,
                plateCompleted,
                parkingCompleted,
                plateCount,
                queueTotal,
                queueConsumed,
                matchedCount,
                ocrErrorCount,
                queueEmptyCount,
                processedFrames,
                processedUntilMs,
                lastEventSeq,
                durationMs,
                mediaUrl,
                timelineUrl,
                errorInfo,
                rows);
    }

    private void streamSessionEvents(WookLiveSession session, long afterSeq, HttpServletResponse response) {
        long cursor = afterSeq;
        while (!shuttingDown.get()) {
            List<ReactEventEnvelope> batch = new ArrayList<>();
            boolean done;
            synchronized (session.eventLogLock) {
                if (session.retired) {
                    return;
                }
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
                    if (session.finished) {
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
                done = session.finished && cursor >= session.lastEventSeq;
            }

            try {
                OutputStream out = response.getOutputStream();
                for (ReactEventEnvelope event : batch) {
                    byte[] json = eventWriter.writeValueAsBytes(event);
                    out.write(json);
                    out.write('\n');
                }
                out.flush();
                response.flushBuffer();
            } catch (IOException clientDisconnected) {
                // GET 이벤트 구독 연결 종료는 명시적 cancel과 구분하며 백그라운드 분석을 유지한다.
                return;
            }

            if (done) {
                return;
            }
        }
    }

    private void runSession(WookLiveSession session) {
        try {
            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isFinished()) {
                    return;
                }
                session.status = "RUNNING";
                session.stage = "PLATE";
            }

            // 1단계: Python 번호판 분석 완료 후 번호판 입력 임시 파일만 즉시 정리한다.
            boolean plateSucceeded = runPlatePhase(session);
            session.cleanupPlateTempFile();

            if (!plateSucceeded || session.canceled.get() || session.isFinished()) {
                return;
            }

            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isFinished()) {
                    return;
                }
                session.stage = "PARKING";
            }

            // 2단계: plate source_complete 이후 Python 주차 분석을 실행한다.
            boolean parkingSucceeded = runParkingPhase(session);
            if (!parkingSucceeded || session.canceled.get() || session.isFinished()) {
                return;
            }

            // 3단계: 디스크 타임라인 원자적 게시 및 주차 원본 미디어 접근 가능 여부 확인 후에만 COMPLETED 전환
            long durationMs;
            Object layoutObject;
            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isFinished()) {
                    return;
                }
                session.stage = "FINALIZING";
                durationMs = Math.max(0L, session.maxObservedParkingTimeMs);
                layoutObject = session.layoutReadyData != null
                        ? session.layoutReadyData
                        : buildFallbackLayoutFromContext(session.parkingContext);
            }

            FinalizedTimeline finalized;
            try {
                finalized = session.timelineWriter.finalizeAtomically(
                        durationMs, layoutObject, session.parkingMediaFile);
            } catch (TimelineLimitExceededException limitExceeded) {
                synchronized (session.stateLock) {
                    failSessionLocked(session, limitExceeded.getCode(), limitExceeded.getMessage());
                }
                return;
            } catch (IOException ioError) {
                synchronized (session.stateLock) {
                    failSessionLocked(
                            session,
                            "PLAYBACK_PREPARE_FAILED",
                            "분석 완료 후 타임라인 또는 미디어 준비에 실패했습니다: " + ioError.getMessage());
                }
                return;
            }

            synchronized (sessionCapacityLock) {
                long maxDisk = storageService.getMaxStorageDiskBytes();
                long targetBeforeAdd = maxDisk - finalized.timelineBytes();
                if (totalStorageDiskBytes.get() > targetBeforeAdd) {
                    reclaimStorageDiskSpace(targetBeforeAdd, session.sessionId);
                }
                if (totalStorageDiskBytes.get() + finalized.timelineBytes() > maxDisk) {
                    WookLiveAnalysisStorageService.deleteQuietly(finalized.timelineFile());
                    synchronized (session.stateLock) {
                        failSessionLocked(
                                session,
                                "STORAGE_LIMIT_EXCEEDED",
                                "완성된 타임라인 디스크 보관 한도를 초과했습니다.");
                    }
                    return;
                }
                totalStorageDiskBytes.addAndGet(finalized.timelineBytes());
            }

            boolean committedCompleted;
            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isFinished()) {
                    committedCompleted = false;
                } else {
                    session.timelineFile = finalized.timelineFile();
                    session.timelineSizeBytes = finalized.timelineBytes();
                    session.durationMs = durationMs;
                    session.mediaReady = true;
                    session.timelineReady = true;
                    session.mediaUrl = BASE_PATH + "/sessions/" + session.sessionId + "/media/parking";
                    session.timelineUrl = BASE_PATH + "/sessions/" + session.sessionId + "/timeline";
                    session.status = "COMPLETED";
                    session.stage = "COMPLETED";
                    session.appendTerminalEvent("spring", "complete", null, session.buildCompleteData(), true);
                    committedCompleted = true;
                }
            }

            if (!committedCompleted) {
                WookLiveAnalysisStorageService.deleteQuietly(finalized.timelineFile());
                totalStorageDiskBytes.addAndGet(-finalized.timelineBytes());
            }
        } catch (Throwable unexpected) {
            if (!session.canceled.get()) {
                log.error("실시간 분석 세션 처리 중 예기치 못한 오류: sessionId={}", session.sessionId, unexpected);
                synchronized (session.stateLock) {
                    if (!session.canceled.get() && !session.isFinished()) {
                        String msg = unexpected.getMessage() == null || unexpected.getMessage().isBlank()
                                ? "실시간 분석 처리 중 내부 오류가 발생했습니다."
                                : unexpected.getMessage();
                        failSessionLocked(session, "INTERNAL_ERROR", msg);
                    }
                }
            }
        } finally {
            session.abortActiveStreamHandle();
            session.ensureFinished();
            session.cleanupPlateTempFile();
            session.timelineWriter.closeAndCleanupStaging();
            boolean keepPlaybackArtifacts;
            synchronized (session.stateLock) {
                keepPlaybackArtifacts = "COMPLETED".equals(session.status)
                        && session.mediaReady
                        && session.timelineReady
                        && !session.retired;
            }
            if (!keepPlaybackArtifacts) {
                // 실패·취소된 세션의 주차 미디어와 불완전 타임라인은 즉시 정리한다.
                releaseSessionStorageAndCleanup(session, true);
            }
            releaseActiveSlotOnce(session);
        }
    }

    private boolean runPlatePhase(WookLiveSession session) {
        StreamHandle handle = new StreamHandle();
        if (!session.activateStreamHandle(handle)) {
            return false;
        }
        try {
            StreamOutcome outcome = pythonClient.streamPlate(
                    session.sessionId,
                    session.plateTempFile,
                    session.plateFilename,
                    session.plateMediaType,
                    handle,
                    event -> handlePlateEvent(session, event));
            return handlePhaseOutcome(session, "plate", outcome);
        } finally {
            session.clearStreamHandle(handle);
        }
    }

    private boolean runParkingPhase(WookLiveSession session) {
        StreamHandle handle = new StreamHandle();
        if (!session.activateStreamHandle(handle)) {
            return false;
        }
        try {
            StreamOutcome outcome = pythonClient.streamParking(
                    session.sessionId,
                    session.parkingMediaFile,
                    session.parkingFilename,
                    session.parkingMediaType,
                    session.parkingContextJson,
                    handle,
                    event -> handleParkingEvent(session, event));
            return handlePhaseOutcome(session, "parking", outcome);
        } finally {
            session.clearStreamHandle(handle);
        }
    }

    private boolean handlePhaseOutcome(WookLiveSession session, String source, StreamOutcome outcome) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || outcome.status() == OutcomeStatus.CANCELED) {
                return false;
            }
            if (outcome.status() == OutcomeStatus.COMPLETED) {
                return "plate".equals(source) ? session.plateCompleted : session.parkingCompleted;
            }
            if (outcome.status() == OutcomeStatus.HANDLED_FAILURE) {
                return false;
            }
            if (!session.isFinished()) {
                failSessionLocked(
                        session,
                        outcome.errorCode() != null ? outcome.errorCode() : "UPSTREAM_ERROR",
                        outcome.errorMessage() != null ? outcome.errorMessage() : "Python " + source + " 분석에 실패했습니다.");
            }
            return false;
        }
    }

    private StreamDecision handlePlateEvent(WookLiveSession session, PythonNdjsonEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isFinished()) {
                return StreamDecision.CANCELED;
            }
            StreamDecision seqDecision = recordPythonSeqLocked(session, session.seenPlateSeqs, event.seq());
            if (seqDecision != null) {
                return seqDecision;
            }

            return switch (event.type()) {
                case "plate_result" -> processPlateResultLocked(session, event);
                case "source_complete" -> processSourceCompleteLocked(session, event, "plate");
                case "error" -> processPythonErrorLocked(session, event);
                case "layout_ready", "vehicle_entered", "tracking_frame", "parking_changed" ->
                        failSessionAndStopLocked(
                                session,
                                "INVALID_EVENT",
                                "plate 스트림에서 허용되지 않는 이벤트 타입입니다: " + event.type());
                default -> forwardAuxiliaryEventLocked(session, event);
            };
        }
    }

    private StreamDecision handleParkingEvent(WookLiveSession session, PythonNdjsonEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isFinished()) {
                return StreamDecision.CANCELED;
            }
            StreamDecision seqDecision = recordPythonSeqLocked(session, session.seenParkingSeqs, event.seq());
            if (seqDecision != null) {
                return seqDecision;
            }

            if (event.videoTimeMs() != null && event.videoTimeMs() > session.maxObservedParkingTimeMs) {
                session.maxObservedParkingTimeMs = event.videoTimeMs();
            }

            return switch (event.type()) {
                case "layout_ready" -> processLayoutReadyLocked(session, event);
                case "vehicle_entered" -> processVehicleEnteredLocked(session, event);
                case "tracking_frame" -> processTrackingFrameLocked(session, event);
                case "parking_changed" -> processParkingChangedLocked(session, event);
                case "source_complete" -> processSourceCompleteLocked(session, event, "parking");
                case "error" -> processPythonErrorLocked(session, event);
                case "plate_result" -> failSessionAndStopLocked(
                        session,
                        "INVALID_EVENT",
                        "parking 스트림에서 plate_result 이벤트는 허용되지 않습니다.");
                default -> forwardAuxiliaryEventLocked(session, event);
            };
        }
    }

    private StreamDecision recordPythonSeqLocked(WookLiveSession session, Set<Long> seenSeqs, long seq) {
        if (seenSeqs.contains(seq)) {
            return StreamDecision.CONTINUE;
        }
        if (seenSeqs.size() >= maxSeenSeqsPerSource) {
            return failSessionAndStopLocked(
                    session,
                    "SEQ_TRACKING_LIMIT_EXCEEDED",
                    "Python 이벤트 시퀀스 추적 한도(" + maxSeenSeqsPerSource + ")를 초과했습니다.");
        }
        seenSeqs.add(seq);
        return null;
    }

    private StreamDecision processPlateResultLocked(WookLiveSession session, PythonNdjsonEvent event) {
        JsonNode data = event.data();
        JsonNode orderNode = data.path("entry_order");
        if (!orderNode.isIntegralNumber() || orderNode.asInt() < 1) {
            return failSessionAndStopLocked(
                    session,
                    "INVALID_EVENT",
                    "plate_result의 entry_order는 1 이상의 정수여야 합니다.");
        }
        int entryOrder = orderNode.asInt();

        String detectionId = extractOptionalId(data, "detection_id");
        String dedupeKey = detectionId != null ? "det:" + detectionId : "order:" + entryOrder;
        if (session.plateQueue.isDuplicate(dedupeKey)) {
            return StreamDecision.CONTINUE;
        }
        if (!session.plateQueue.canAdd()) {
            return failSessionAndStopLocked(
                    session,
                    "PLATE_QUEUE_LIMIT_EXCEEDED",
                    "번호판 FIFO 큐 허용 한도(" + maxPlateQueueSize + ")를 초과했습니다.");
        }
        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }

        JsonNode plateNode = data.path("plate");
        String rawPlate = (plateNode.isNull() || plateNode.isMissingNode()) ? null : plateNode.asString(null);
        String trimmedPlate = rawPlate == null ? null : rawPlate.replace(" ", "").trim();
        if (trimmedPlate != null && trimmedPlate.isEmpty()) {
            trimmedPlate = null;
        }

        String rawOcr = data.path("ocr_status").asString("").trim().toUpperCase(Locale.ROOT);
        String normalizedOcrStatus = ("OK".equals(rawOcr) && trimmedPlate != null) ? "OK" : "OCR_ERROR";
        String effectivePlate = "OK".equals(normalizedOcrStatus) ? trimmedPlate : null;
        ConfidenceSnapshot plateConfidence = parseConfidence(data.path("confidence"));

        session.plateQueue.addCandidate(
                dedupeKey,
                detectionId,
                entryOrder,
                effectivePlate,
                normalizedOcrStatus,
                plateConfidence);

        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data);
        return StreamDecision.CONTINUE;
    }

    private StreamDecision processLayoutReadyLocked(WookLiveSession session, PythonNdjsonEvent event) {
        try {
            WookLiveZoneContextService.validateLayoutReadyData(session.zoneSeatNosById, event.data());
        } catch (IllegalArgumentException invalidLayout) {
            return failSessionAndStopLocked(session, "LAYOUT_MISMATCH", invalidLayout.getMessage());
        }
        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }
        session.layoutReadyData = event.data();
        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), event.data());
        return StreamDecision.CONTINUE;
    }

    private StreamDecision processVehicleEnteredLocked(WookLiveSession session, PythonNdjsonEvent event) {
        JsonNode data = event.data();
        String analysisVehicleId = extractOptionalId(data, "analysis_vehicle_id");
        if (analysisVehicleId == null || analysisVehicleId.isBlank()) {
            return failSessionAndStopLocked(
                    session,
                    "INVALID_EVENT",
                    "vehicle_entered의 analysis_vehicle_id가 비어 있습니다.");
        }

        if (session.vehiclesById.containsKey(analysisVehicleId)) {
            return StreamDecision.CONTINUE;
        }

        if (session.vehiclesById.size() >= maxVehiclesPerSession) {
            return failSessionAndStopLocked(
                    session,
                    "VEHICLE_LIMIT_EXCEEDED",
                    "세션 추적 차량 한도(" + maxVehiclesPerSession + ")를 초과했습니다.");
        }
        if (!session.canAppendEvents(2)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }

        String initialTrackId = extractOptionalId(data, "initial_track_id");
        JsonNode orderNode = data.path("entry_order");
        int entryOrder = (orderNode.isIntegralNumber() && orderNode.asInt() >= 1)
                ? orderNode.asInt()
                : session.vehiclesById.size() + 1;
        ConfidenceSnapshot enteredConfidence = parseConfidence(data.path("confidence"));

        WookLivePlateItem plateItem = session.plateQueue.pollNext();
        String detectionId;
        String plate;
        String ocrStatus;
        String matchStatus;
        ConfidenceSnapshot mergedConfidence;
        if (plateItem == null) {
            detectionId = null;
            plate = null;
            ocrStatus = null;
            matchStatus = "QUEUE_EMPTY";
            mergedConfidence = enteredConfidence;
            session.queueEmptyCount++;
        } else {
            detectionId = plateItem.detectionId();
            plate = plateItem.plate();
            ocrStatus = plateItem.ocrStatus();
            mergedConfidence = mergeMatchedConfidence(enteredConfidence, plateItem.confidence());
            if ("OK".equals(ocrStatus)) {
                matchStatus = "MATCHED";
                session.matchedCount++;
            } else {
                matchStatus = "OCR_ERROR";
                session.ocrErrorCount++;
            }
        }

        WookLiveVehicleBinding binding = new WookLiveVehicleBinding(
                analysisVehicleId,
                initialTrackId,
                entryOrder,
                event.videoTimeMs(),
                detectionId,
                plate,
                ocrStatus,
                matchStatus,
                mergedConfidence);

        PendingParkingState buffered = session.pendingParkingByVehicleId.remove(analysisVehicleId);
        if (buffered != null) {
            binding.latestParkingStatus = buffered.parkingStatus();
            binding.latestSeatIds = buffered.seatIds();
            binding.latestSeatNos = buffered.seatNos();
            binding.version = Math.max(binding.version, buffered.version());
            binding.confidence = mergeParkingConfidence(binding.confidence, buffered.confidence());
        }

        MatchResultData matchData = new MatchResultData(
                analysisVehicleId,
                initialTrackId,
                detectionId,
                plate,
                ocrStatus,
                matchStatus,
                session.plateQueue.totalCount(),
                session.plateQueue.consumedCount(),
                binding.confidence);

        session.vehiclesById.put(analysisVehicleId, binding);
        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data);
        long matchEventSeq = session.appendNonTerminalEvent(
                "spring", "match_result", event.videoTimeMs(), matchData);

        try {
            session.timelineWriter.appendEvent(matchEventSeq, "match_result", event.videoTimeMs(), matchData);
        } catch (TimelineLimitExceededException limitExceeded) {
            return failSessionAndStopLocked(session, limitExceeded.getCode(), limitExceeded.getMessage());
        } catch (IOException ioError) {
            return failSessionAndStopLocked(
                    session, "TIMELINE_WRITE_ERROR", "타임라인 이벤트 기록에 실패했습니다: " + ioError.getMessage());
        }

        return StreamDecision.CONTINUE;
    }

    private StreamDecision processTrackingFrameLocked(WookLiveSession session, PythonNdjsonEvent event) {
        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }

        JsonNode data = event.data();
        long ptsMs = resolveFramePtsMs(data, event.videoTimeMs());
        if (ptsMs > session.maxObservedParkingTimeMs) {
            session.maxObservedParkingTimeMs = ptsMs;
        }
        JsonNode processedUntilNode = data.path("processed_until_ms");
        if (processedUntilNode.isNumber() && Double.isFinite(processedUntilNode.asDouble())) {
            long processedMs = Math.round(processedUntilNode.asDouble());
            if (processedMs >= 0L) {
                session.processedUntilMs = session.processedUntilMs == null
                        ? processedMs
                        : Math.max(session.processedUntilMs, processedMs);
                if (processedMs > session.maxObservedParkingTimeMs) {
                    session.maxObservedParkingTimeMs = processedMs;
                }
            }
        }

        // tracking_frame만으로는 번호판 큐를 소비하지 않으며,
        // 추적 ID가 바뀌어도 동일 analysis_vehicle_id의 번호판 연결을 유지한다.
        JsonNode tracksNode = data.path("tracks");
        if (tracksNode.isArray()) {
            for (JsonNode track : tracksNode) {
                if (!track.isObject()) {
                    continue;
                }
                String vehicleId = extractOptionalId(track, "analysis_vehicle_id");
                String trackId = extractOptionalId(track, "track_id");
                if (vehicleId != null && trackId != null) {
                    WookLiveVehicleBinding existing = session.vehiclesById.get(vehicleId);
                    if (existing != null) {
                        existing.latestTrackId = trackId;
                    }
                }
            }
        }

        // 과거 프레임은 수신 당시 그대로 디스크 타임라인에 기록하며 최종 상태로 소급 덮어쓰지 않는다.
        try {
            session.timelineWriter.appendFrame(ptsMs, data);
        } catch (TimelineLimitExceededException limitExceeded) {
            return failSessionAndStopLocked(session, limitExceeded.getCode(), limitExceeded.getMessage());
        } catch (IOException ioError) {
            return failSessionAndStopLocked(
                    session, "TIMELINE_WRITE_ERROR", "타임라인 프레임 기록에 실패했습니다: " + ioError.getMessage());
        }

        session.processedFrames++;
        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data);
        return StreamDecision.CONTINUE;
    }

    private StreamDecision processParkingChangedLocked(WookLiveSession session, PythonNdjsonEvent event) {
        JsonNode data = event.data();
        String analysisVehicleId = extractOptionalId(data, "analysis_vehicle_id");
        JsonNode versionNode = data.path("version");
        String parkingStatus = data.path("parking_status").asString("").trim().toUpperCase(Locale.ROOT);

        if (analysisVehicleId == null
                || !versionNode.isIntegralNumber()
                || versionNode.asInt() < 1
                || !VALID_PARKING_STATUSES.contains(parkingStatus)) {
            return failSessionAndStopLocked(
                    session,
                    "INVALID_EVENT",
                    "parking_changed 이벤트 형식이 올바르지 않습니다.");
        }
        int version = versionNode.asInt();

        ValidatedSeats validatedSeats;
        try {
            validatedSeats = validateAndExtractParkingSeats(data, session.zoneSeatNosById);
        } catch (IllegalArgumentException invalidSeats) {
            return failSessionAndStopLocked(session, "SEAT_MISMATCH", invalidSeats.getMessage());
        }

        Integer previousVersion = session.lastParkingVersionByVehicleId.get(analysisVehicleId);
        if (previousVersion != null && version <= previousVersion) {
            return StreamDecision.CONTINUE;
        }
        if (previousVersion == null && session.lastParkingVersionByVehicleId.size() >= maxVehiclesPerSession) {
            return failSessionAndStopLocked(
                    session,
                    "VEHICLE_LIMIT_EXCEEDED",
                    "세션 주차 상태 추적 차량 한도(" + maxVehiclesPerSession + ")를 초과했습니다.");
        }
        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }

        ConfidenceSnapshot parkingConfidence = parseConfidence(data.path("confidence"));
        session.lastParkingVersionByVehicleId.put(analysisVehicleId, version);

        WookLiveVehicleBinding binding = session.vehiclesById.get(analysisVehicleId);
        if (binding != null) {
            binding.latestParkingStatus = parkingStatus;
            binding.latestSeatIds = validatedSeats.seatIds();
            binding.latestSeatNos = validatedSeats.seatNos();
            binding.version = Math.max(binding.version, version);
            binding.confidence = mergeParkingConfidence(binding.confidence, parkingConfidence);
        } else {
            PendingParkingState prev = session.pendingParkingByVehicleId.get(analysisVehicleId);
            ConfidenceSnapshot mergedPending = prev == null
                    ? parkingConfidence
                    : mergeParkingConfidence(prev.confidence(), parkingConfidence);
            session.pendingParkingByVehicleId.put(
                    analysisVehicleId,
                    new PendingParkingState(
                            version, parkingStatus, validatedSeats.seatIds(), validatedSeats.seatNos(), mergedPending));
        }

        long eventSeq = session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data);
        try {
            session.timelineWriter.appendEvent(eventSeq, "parking_changed", event.videoTimeMs(), data);
        } catch (TimelineLimitExceededException limitExceeded) {
            return failSessionAndStopLocked(session, limitExceeded.getCode(), limitExceeded.getMessage());
        } catch (IOException ioError) {
            return failSessionAndStopLocked(
                    session, "TIMELINE_WRITE_ERROR", "타임라인 주차 변경 이벤트 기록에 실패했습니다: " + ioError.getMessage());
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision processSourceCompleteLocked(
            WookLiveSession session,
            PythonNdjsonEvent event,
            String expectedSource) {
        JsonNode data = event.data();
        String dataSource = data.path("source").asString("").trim();
        if (!dataSource.isEmpty() && !expectedSource.equals(dataSource)) {
            return failSessionAndStopLocked(
                    session,
                    "INVALID_EVENT",
                    "source_complete의 data.source가 일치하지 않습니다: " + dataSource);
        }
        JsonNode processedUntilNode = data.path("processed_until_ms");
        Long processedUntilMs = null;
        if (!processedUntilNode.isMissingNode() && !processedUntilNode.isNull()) {
            if (!processedUntilNode.isNumber()
                    || !Double.isFinite(processedUntilNode.asDouble())
                    || processedUntilNode.asDouble() < 0) {
                return failSessionAndStopLocked(
                        session,
                        "INVALID_EVENT",
                        "source_complete의 processed_until_ms가 올바르지 않습니다.");
            }
            processedUntilMs = Math.round(processedUntilNode.asDouble());
        }

        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }

        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data);
        if ("plate".equals(expectedSource)) {
            session.plateCompleted = true;
            session.plateQueue.sealByEntryOrder();
        } else {
            session.parkingCompleted = true;
            if (processedUntilMs != null) {
                session.processedUntilMs = session.processedUntilMs == null
                        ? processedUntilMs
                        : Math.max(session.processedUntilMs, processedUntilMs);
                if (processedUntilMs > session.maxObservedParkingTimeMs) {
                    session.maxObservedParkingTimeMs = processedUntilMs;
                }
            }
        }
        return StreamDecision.COMPLETED;
    }

    private StreamDecision processPythonErrorLocked(WookLiveSession session, PythonNdjsonEvent event) {
        JsonNode data = event.data();
        String code = data.path("code").asString("PYTHON_ERROR");
        if (code.isBlank()) {
            code = "PYTHON_ERROR";
        }
        String message = data.path("message").asString("Python 실시간 분석 중 오류가 발생했습니다.");
        if (message.isBlank()) {
            message = "Python 실시간 분석 중 오류가 발생했습니다.";
        }
        boolean fatal = data.path("fatal").asBoolean(true);

        if (fatal) {
            session.status = "FAILED";
            session.stage = "FAILED";
            session.fatalErrorCode = code;
            session.fatalErrorMessage = message;
            session.appendTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data, false);
            session.appendTerminalEvent("spring", "complete", null, session.buildCompleteData(), true);
            return StreamDecision.HANDLED_FAILURE;
        }

        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }
        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), data);
        return StreamDecision.CONTINUE;
    }

    private StreamDecision forwardAuxiliaryEventLocked(WookLiveSession session, PythonNdjsonEvent event) {
        if (!session.canAppendEvents(1)) {
            return failSessionAndStopLocked(
                    session,
                    "EVENT_LIMIT_EXCEEDED",
                    "세션 이벤트 보관 한도(" + maxEventsPerSession + ")를 초과했습니다.");
        }
        session.appendNonTerminalEvent(event.source(), event.type(), event.videoTimeMs(), event.data());
        return StreamDecision.CONTINUE;
    }

    private StreamDecision failSessionAndStopLocked(WookLiveSession session, String code, String message) {
        failSessionLocked(session, code, message);
        return StreamDecision.HANDLED_FAILURE;
    }

    private void failSessionLocked(WookLiveSession session, String code, String message) {
        if (session.canceled.get() || session.isFinished()) {
            return;
        }
        session.status = "FAILED";
        session.stage = "FAILED";
        session.mediaReady = false;
        session.timelineReady = false;
        session.mediaUrl = null;
        session.timelineUrl = null;
        session.fatalErrorCode = code;
        session.fatalErrorMessage = message;
        session.appendTerminalEvent("spring", "error", null, new ErrorEventData(code, message, true), false);
        session.appendTerminalEvent("spring", "complete", null, session.buildCompleteData(), true);
    }

    private WookLiveSession requireOwnedSession(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            zoneContextService.verifyAdmin(loginUser);
            throw WookLiveAnalysisException.sessionNotFound();
        }
        WookLiveSession session = sessions.get(sessionId);
        if (session == null) {
            zoneContextService.verifyAdmin(loginUser);
            throw WookLiveAnalysisException.sessionNotFound();
        }
        zoneContextService.verifyAdminSessionOwnership(loginUser, session.ownerAdminId, session.branchId);
        return session;
    }

    private void cleanupExpiredSessionsSafe() {
        try {
            cleanupExpiredSessions();
        } catch (Throwable t) {
            log.warn("실시간 분석 만료 세션 정리 중 오류", t);
        }
    }

    void cleanupExpiredSessions() {
        Instant now = Instant.now();
        Instant completedCutoff = now.minus(completedSessionTtl);
        Instant failedCutoff = now.minus(finishedSessionTtl);
        List<WookLiveSession> idleFinished = new ArrayList<>();

        for (WookLiveSession session : sessions.values()) {
            Instant finishedAt = session.getFinishedAt();
            if (finishedAt == null) {
                continue;
            }
            if (session.hasActiveReadersOrSubscribers()) {
                continue;
            }
            Instant cutoff = "COMPLETED".equals(session.status) ? completedCutoff : failedCutoff;
            if (finishedAt.isBefore(cutoff)) {
                evictSession(session);
            } else {
                idleFinished.add(session);
            }
        }
        if (sessions.size() > maxStoredSessions && !idleFinished.isEmpty()) {
            idleFinished.sort(Comparator.comparing(WookLiveSession::getFinishedAt));
            int toRemove = sessions.size() - maxStoredSessions;
            for (int i = 0; i < idleFinished.size() && toRemove > 0; i++) {
                if (evictSession(idleFinished.get(i))) {
                    toRemove--;
                }
            }
        }
    }

    private void evictOldestIdleFinishedSessions(int count, String excludeSessionId) {
        List<WookLiveSession> finished = new ArrayList<>();
        for (WookLiveSession session : sessions.values()) {
            if (session.sessionId.equals(excludeSessionId)) {
                continue;
            }
            if (session.getFinishedAt() != null && !session.hasActiveReadersOrSubscribers()) {
                finished.add(session);
            }
        }
        finished.sort(Comparator.comparing(WookLiveSession::getFinishedAt));
        int removed = 0;
        for (WookLiveSession candidate : finished) {
            if (removed >= count) {
                break;
            }
            if (evictSession(candidate)) {
                removed++;
            }
        }
    }

    private void reclaimStorageDiskSpace(long targetMaxBytes, String excludeSessionId) {
        List<WookLiveSession> candidates = new ArrayList<>();
        for (WookLiveSession session : sessions.values()) {
            if (session.sessionId.equals(excludeSessionId)) {
                continue;
            }
            if (session.getFinishedAt() != null && !session.hasActiveReadersOrSubscribers()) {
                candidates.add(session);
            }
        }
        candidates.sort(Comparator.comparing(WookLiveSession::getFinishedAt));
        for (WookLiveSession candidate : candidates) {
            if (totalStorageDiskBytes.get() <= targetMaxBytes) {
                break;
            }
            evictSession(candidate);
        }
    }

    private boolean evictSession(WookLiveSession session) {
        synchronized (session.stateLock) {
            if (!session.isFinished() || session.hasActiveReadersOrSubscribers() || session.retired) {
                return false;
            }
            session.retire();
        }
        sessions.remove(session.sessionId, session);
        latestByOwner.remove(new AdminBranchKey(session.ownerAdminId, session.branchId), session);
        releaseSessionStorageAndCleanup(session, true);
        WookAnalysisVideoExportService exportService = exportServiceProvider.getIfAvailable();
        if (exportService != null) {
            exportService.expireSessionExports(WookAnalysisVideoExportEntity.TYPE_ENTRY, session.sessionId);
        }
        return true;
    }

    private void releaseSessionStorageAndCleanup(WookLiveSession session, boolean deletePlaybackFiles) {
        session.cleanupPlateTempFile();
        session.timelineWriter.closeAndCleanupStaging();
        if (deletePlaybackFiles) {
            long freed = session.detachAndDeletePlaybackFiles();
            if (freed > 0L) {
                totalStorageDiskBytes.addAndGet(-freed);
            }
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

    private void releaseActiveSlotOnce(WookLiveSession session) {
        if (session.activeSlotReleased.compareAndSet(false, true)) {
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

    private static Map<String, Object> buildFallbackLayoutFromContext(ParkingContext context) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("source_width", context.referenceWidth());
        map.put("source_height", context.referenceHeight());
        map.put("seats", context.seats());
        return map;
    }

    private static long resolveFramePtsMs(JsonNode data, Long eventVideoTimeMs) {
        JsonNode ptsNode = data.path("pts_ms");
        if (ptsNode.isNumber() && Double.isFinite(ptsNode.asDouble())) {
            return Math.max(0L, Math.round(ptsNode.asDouble()));
        }
        return eventVideoTimeMs != null ? Math.max(0L, eventVideoTimeMs) : 0L;
    }

    private static ValidatedSeats validateAndExtractParkingSeats(
            JsonNode data, Map<Long, String> zoneSeatNosById) {
        JsonNode seatIdsNode = data.path("seat_ids");
        JsonNode seatNosNode = data.path("seat_nos");

        List<Long> seatIds = new ArrayList<>();
        if (!seatIdsNode.isMissingNode() && !seatIdsNode.isNull()) {
            if (!seatIdsNode.isArray()) {
                throw new IllegalArgumentException("parking_changed의 seat_ids는 배열이어야 합니다.");
            }
            Set<Long> seenIds = new HashSet<>(seatIdsNode.size());
            for (JsonNode item : seatIdsNode) {
                if (!item.isIntegralNumber()) {
                    throw new IllegalArgumentException("parking_changed의 seat_ids에 유효하지 않은 값이 있습니다.");
                }
                long seatId = item.asLong();
                if (!seenIds.add(seatId)) {
                    throw new IllegalArgumentException("parking_changed의 seat_ids에 중복된 값이 있습니다: " + seatId);
                }
                if (!zoneSeatNosById.containsKey(seatId)) {
                    throw new IllegalArgumentException("구역에 등록되지 않은 seat_id입니다: " + seatId);
                }
                seatIds.add(seatId);
            }
        }

        List<String> seatNos = new ArrayList<>();
        if (!seatNosNode.isMissingNode() && !seatNosNode.isNull()) {
            if (!seatNosNode.isArray()) {
                throw new IllegalArgumentException("parking_changed의 seat_nos는 배열이어야 합니다.");
            }
            for (JsonNode item : seatNosNode) {
                if (!item.isString() || item.asString().isBlank()) {
                    throw new IllegalArgumentException("parking_changed의 seat_nos에 유효하지 않은 값이 있습니다.");
                }
                seatNos.add(item.asString());
            }
        }

        if (!seatNos.isEmpty()) {
            if (seatIds.isEmpty()) {
                throw new IllegalArgumentException("seat_id 없이 seat_nos만 전달할 수 없습니다.");
            }
            if (seatNos.size() != seatIds.size()) {
                throw new IllegalArgumentException("seat_ids와 seat_nos의 길이가 일치하지 않습니다.");
            }
            for (int i = 0; i < seatIds.size(); i++) {
                String expected = zoneSeatNosById.get(seatIds.get(i));
                if (!expected.equals(seatNos.get(i))) {
                    throw new IllegalArgumentException(
                            "seat_id(" + seatIds.get(i) + ")와 seat_no(" + seatNos.get(i)
                                    + ")가 DB 주차면(" + expected + ")과 일치하지 않습니다.");
                }
            }
        }

        List<String> resolvedSeatNos = new ArrayList<>(seatIds.size());
        for (Long id : seatIds) {
            resolvedSeatNos.add(zoneSeatNosById.get(id));
        }
        return new ValidatedSeats(List.copyOf(seatIds), List.copyOf(resolvedSeatNos));
    }

    private static ConfidenceSnapshot parseConfidence(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        Double vehicleDetection = parseUnitInterval(node.path("vehicle_detection"));
        Double plateDetection = parseUnitInterval(node.path("plate_detection"));
        Double ocrVoteAgreement = parseUnitInterval(node.path("ocr_vote_agreement"));
        if (vehicleDetection == null && plateDetection == null && ocrVoteAgreement == null) {
            return null;
        }
        return new ConfidenceSnapshot(vehicleDetection, plateDetection, ocrVoteAgreement);
    }

    private static Double parseUnitInterval(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
            return null;
        }
        double value = node.asDouble();
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            return null;
        }
        return value;
    }

    private static ConfidenceSnapshot mergeMatchedConfidence(
            ConfidenceSnapshot vehicleConfidence, ConfidenceSnapshot plateConfidence) {
        if (vehicleConfidence == null && plateConfidence == null) {
            return null;
        }
        Double vehicleDetection = firstNonNull(
                vehicleConfidence == null ? null : vehicleConfidence.vehicleDetection(),
                plateConfidence == null ? null : plateConfidence.vehicleDetection());
        Double plateDetection = firstNonNull(
                plateConfidence == null ? null : plateConfidence.plateDetection(),
                vehicleConfidence == null ? null : vehicleConfidence.plateDetection());
        Double ocrVoteAgreement = firstNonNull(
                plateConfidence == null ? null : plateConfidence.ocrVoteAgreement(),
                vehicleConfidence == null ? null : vehicleConfidence.ocrVoteAgreement());
        if (vehicleDetection == null && plateDetection == null && ocrVoteAgreement == null) {
            return null;
        }
        return new ConfidenceSnapshot(vehicleDetection, plateDetection, ocrVoteAgreement);
    }

    private static ConfidenceSnapshot mergeParkingConfidence(
            ConfidenceSnapshot existing, ConfidenceSnapshot incoming) {
        if (incoming == null) {
            return existing;
        }
        if (existing == null) {
            return incoming;
        }
        Double vehicleDetection = firstNonNull(incoming.vehicleDetection(), existing.vehicleDetection());
        Double plateDetection = firstNonNull(existing.plateDetection(), incoming.plateDetection());
        Double ocrVoteAgreement = firstNonNull(existing.ocrVoteAgreement(), incoming.ocrVoteAgreement());
        if (vehicleDetection == null && plateDetection == null && ocrVoteAgreement == null) {
            return null;
        }
        return new ConfidenceSnapshot(vehicleDetection, plateDetection, ocrVoteAgreement);
    }

    private static Double firstNonNull(Double primary, Double fallback) {
        return primary != null ? primary : fallback;
    }

    private static String parseUuid(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw WookLiveAnalysisException.badRequest("INVALID_REQUEST_ID", fieldName + "가 필요합니다.");
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw WookLiveAnalysisException.badRequest("INVALID_REQUEST_ID", fieldName + "는 UUID 형식이어야 합니다.");
        }
    }

    private static String validateAndNormalizePlate(String plateNumber) {
        if (plateNumber == null) {
            throw WookLiveAnalysisException.badRequest("INVALID_PLATE_NUMBER", "차량 번호판을 입력해 주세요.");
        }
        String normalized = plateNumber.replaceAll("\\s+", "");
        if (normalized.isEmpty()) {
            throw WookLiveAnalysisException.badRequest("INVALID_PLATE_NUMBER", "차량 번호판을 입력해 주세요.");
        }
        if (normalized.length() > 20) {
            throw WookLiveAnalysisException.badRequest("INVALID_PLATE_NUMBER", "차량 번호판은 1~20자여야 합니다.");
        }
        return normalized;
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String extractOptionalId(JsonNode data, String... keys) {
        for (String key : keys) {
            JsonNode node = data.path(key);
            if (node.isString()) {
                String value = node.asString().trim();
                if (!value.isEmpty()) {
                    return value;
                }
            } else if (node.isIntegralNumber()) {
                return Long.toString(node.asLong());
            }
        }
        return null;
    }

    private static String safeFilename(String originalFilename, String fallback) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return fallback;
        }
        String normalized = originalFilename.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = (slash >= 0 ? normalized.substring(slash + 1) : normalized).trim();
        return name.isBlank() ? fallback : name;
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    private record AdminBranchKey(Long adminId, Long branchId) {
    }

    private record ValidatedSeats(List<Long> seatIds, List<String> seatNos) {
    }

    private record PendingParkingState(
            int version,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            ConfidenceSnapshot confidence) {
    }

    private record SavedRequestRecord(String requestHash, VehicleDirectSaveResponse response) {
    }

    private record VehicleRowSnapshot(
            String analysisVehicleId,
            String initialTrackId,
            String latestTrackId,
            int entryOrder,
            Long enteredVideoTimeMs,
            String detectionId,
            String plate,
            String ocrStatus,
            String matchStatus,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            ConfidenceSnapshot confidence,
            int version,
            ParkingRecordDto savedRecord,
            String savedPlateNumber,
            Long savedSeatId,
            LocalDateTime savedEntryTime) {
    }

    /**
     * 실시간 분석 전용 번호판 FIFO 큐.
     */
    static final class WookLivePlateQueue {
        private final int maxSize;
        private final Set<String> seenDetectionKeys = new HashSet<>();
        private final List<WookLivePlateItem> candidates = new ArrayList<>();
        private final Deque<WookLivePlateItem> readyQueue = new ArrayDeque<>();
        private int arrivalCounter;
        private int totalCount;
        private int consumedCount;
        private boolean sealed;

        WookLivePlateQueue(int maxSize) {
            this.maxSize = maxSize;
        }

        boolean isDuplicate(String dedupeKey) {
            return seenDetectionKeys.contains(dedupeKey);
        }

        boolean canAdd() {
            return !sealed && candidates.size() < maxSize;
        }

        void addCandidate(
                String dedupeKey,
                String detectionId,
                int entryOrder,
                String plate,
                String ocrStatus) {
            addCandidate(dedupeKey, detectionId, entryOrder, plate, ocrStatus, null);
        }

        void addCandidate(
                String dedupeKey,
                String detectionId,
                int entryOrder,
                String plate,
                String ocrStatus,
                ConfidenceSnapshot confidence) {
            seenDetectionKeys.add(dedupeKey);
            candidates.add(new WookLivePlateItem(
                    detectionId,
                    entryOrder,
                    ++arrivalCounter,
                    plate,
                    ocrStatus,
                    confidence));
        }

        void sealByEntryOrder() {
            if (sealed) {
                return;
            }
            candidates.sort(Comparator.comparingInt(WookLivePlateItem::entryOrder)
                    .thenComparingInt(WookLivePlateItem::arrivalOrder));
            readyQueue.clear();
            readyQueue.addAll(candidates);
            totalCount = readyQueue.size();
            candidates.clear();
            sealed = true;
        }

        WookLivePlateItem pollNext() {
            WookLivePlateItem item = readyQueue.pollFirst();
            if (item != null) {
                consumedCount++;
            }
            return item;
        }

        int totalCount() {
            return sealed ? totalCount : candidates.size();
        }

        int consumedCount() {
            return consumedCount;
        }

        void clearOnCancel() {
            candidates.clear();
            readyQueue.clear();
        }
    }

    record WookLivePlateItem(
            String detectionId,
            int entryOrder,
            int arrivalOrder,
            String plate,
            String ocrStatus,
            ConfidenceSnapshot confidence) {
    }

    static final class WookLiveVehicleBinding {
        final String analysisVehicleId;
        final String initialTrackId;
        final int entryOrder;
        final Long enteredVideoTimeMs;
        final String detectionId;
        final String plate;
        final String ocrStatus;
        final String matchStatus;

        String latestTrackId;
        String latestParkingStatus;
        List<Long> latestSeatIds = List.of();
        List<String> latestSeatNos = List.of();
        ConfidenceSnapshot confidence;
        int version = 1;

        // 사용자 보정·직접 저장 결과 (원본 AI 값과 분리)
        ParkingRecordDto savedRecord;
        String savedPlateNumber;
        Long savedSeatId;
        LocalDateTime savedEntryTime;

        WookLiveVehicleBinding(
                String analysisVehicleId,
                String initialTrackId,
                int entryOrder,
                Long enteredVideoTimeMs,
                String detectionId,
                String plate,
                String ocrStatus,
                String matchStatus,
                ConfidenceSnapshot confidence) {
            this.analysisVehicleId = analysisVehicleId;
            this.initialTrackId = initialTrackId;
            this.latestTrackId = initialTrackId;
            this.entryOrder = entryOrder;
            this.enteredVideoTimeMs = enteredVideoTimeMs;
            this.detectionId = detectionId;
            this.plate = plate;
            this.ocrStatus = ocrStatus;
            this.matchStatus = matchStatus;
            this.confidence = confidence;
        }

        VehicleRowSnapshot snapshot() {
            return new VehicleRowSnapshot(
                    analysisVehicleId,
                    initialTrackId,
                    latestTrackId,
                    entryOrder,
                    enteredVideoTimeMs,
                    detectionId,
                    plate,
                    ocrStatus,
                    matchStatus,
                    latestParkingStatus,
                    latestSeatIds,
                    latestSeatNos,
                    confidence,
                    version,
                    savedRecord,
                    savedPlateNumber,
                    savedSeatId,
                    savedEntryTime);
        }
    }

    static final class WookLiveSession {
        final String sessionId;
        final Long ownerAdminId;
        final Long branchId;
        final Long floorId;
        final Long zoneId;
        final Map<Long, String> zoneSeatNosById;
        final Set<Long> activeSeatIds;
        final ParkingContext parkingContext;
        final String parkingContextJson;
        final Path plateTempFile;
        final String plateFilename;
        final MediaType plateMediaType;
        final String parkingFilename;
        final MediaType parkingMediaType;
        final TimelineWriter timelineWriter;
        final int maxEvents;

        final Object stateLock = new Object();
        final Object saveLock = new Object();
        final Object eventLogLock = new Object();
        final List<ReactEventEnvelope> eventLog = new ArrayList<>();
        final AtomicBoolean canceled = new AtomicBoolean(false);
        final AtomicBoolean activeSlotReleased = new AtomicBoolean(false);
        final AtomicInteger activeSubscribers = new AtomicInteger(0);
        final AtomicInteger activeMediaReaders = new AtomicInteger(0);
        final AtomicInteger activeTimelineReaders = new AtomicInteger(0);

        final Set<Long> seenPlateSeqs = new HashSet<>();
        final Set<Long> seenParkingSeqs = new HashSet<>();
        final WookLivePlateQueue plateQueue;
        final Map<String, WookLiveVehicleBinding> vehiclesById = new LinkedHashMap<>();
        final Map<String, Integer> lastParkingVersionByVehicleId = new HashMap<>();
        final Map<String, PendingParkingState> pendingParkingByVehicleId = new HashMap<>();
        final Map<String, SavedRequestRecord> saveRequestsById = new HashMap<>();

        volatile Future<?> workerFuture;
        StreamHandle activeStreamHandle;

        volatile String status = "ACCEPTED";
        volatile String stage = "ACCEPTED";
        volatile boolean finished;
        volatile boolean retired;
        volatile long lastEventSeq;
        volatile Instant finishedAt;

        Path parkingMediaFile;
        long parkingMediaSizeBytes;
        Path timelineFile;
        long timelineSizeBytes;
        boolean mediaReady;
        boolean timelineReady;
        String mediaUrl;
        String timelineUrl;
        Long durationMs;
        JsonNode layoutReadyData;

        boolean plateCompleted;
        boolean parkingCompleted;
        int matchedCount;
        int ocrErrorCount;
        int queueEmptyCount;
        int processedFrames;
        Long processedUntilMs;
        long maxObservedParkingTimeMs;
        String fatalErrorCode;
        String fatalErrorMessage;

        WookLiveSession(
                String sessionId,
                AuthorizedLiveZoneContext zoneContext,
                String parkingContextJson,
                Path plateTempFile,
                String plateFilename,
                MediaType plateMediaType,
                Path parkingMediaFile,
                long parkingMediaSizeBytes,
                String parkingFilename,
                MediaType parkingMediaType,
                TimelineWriter timelineWriter,
                int maxEvents,
                int maxPlateQueueSize) {
            this.sessionId = sessionId;
            this.ownerAdminId = zoneContext.adminId();
            this.branchId = zoneContext.branchId();
            this.floorId = zoneContext.floorId();
            this.zoneId = zoneContext.zoneId();
            this.zoneSeatNosById = zoneContext.seatNosById();
            this.activeSeatIds = zoneContext.activeSeatIds();
            this.parkingContext = zoneContext.parkingContext();
            this.parkingContextJson = parkingContextJson;
            this.plateTempFile = plateTempFile;
            this.plateFilename = plateFilename;
            this.plateMediaType = plateMediaType;
            this.parkingMediaFile = parkingMediaFile;
            this.parkingMediaSizeBytes = parkingMediaSizeBytes;
            this.parkingFilename = parkingFilename;
            this.parkingMediaType = parkingMediaType;
            this.timelineWriter = timelineWriter;
            this.maxEvents = maxEvents;
            this.plateQueue = new WookLivePlateQueue(maxPlateQueueSize);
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

        boolean hasActiveReadersOrSubscribers() {
            return activeSubscribers.get() > 0
                    || activeMediaReaders.get() > 0
                    || activeTimelineReaders.get() > 0;
        }

        boolean isFinished() {
            return finished;
        }

        Instant getFinishedAt() {
            return finishedAt;
        }

        boolean canAppendEvents(int count) {
            synchronized (eventLogLock) {
                return !finished && !retired && (eventLog.size() + count <= maxEvents);
            }
        }

        long appendNonTerminalEvent(String source, String type, Long videoTimeMs, Object data) {
            synchronized (eventLogLock) {
                if (finished || retired) {
                    return lastEventSeq;
                }
                long seq = ++lastEventSeq;
                eventLog.add(new ReactEventEnvelope(sessionId, seq, source, type, videoTimeMs, data));
                eventLogLock.notifyAll();
                return seq;
            }
        }

        void appendTerminalEvent(
                String source,
                String type,
                Long videoTimeMs,
                Object data,
                boolean markFinished) {
            synchronized (eventLogLock) {
                if (finished || retired) {
                    return;
                }
                long seq = ++lastEventSeq;
                eventLog.add(new ReactEventEnvelope(sessionId, seq, source, type, videoTimeMs, data));
                if (markFinished) {
                    finished = true;
                    finishedAt = Instant.now();
                }
                eventLogLock.notifyAll();
            }
        }

        void ensureFinished() {
            synchronized (eventLogLock) {
                if (!finished) {
                    finished = true;
                    finishedAt = Instant.now();
                }
                eventLogLock.notifyAll();
            }
        }

        void retire() {
            synchronized (eventLogLock) {
                retired = true;
                finished = true;
                eventLog.clear();
                eventLogLock.notifyAll();
            }
        }

        boolean activateStreamHandle(StreamHandle handle) {
            synchronized (stateLock) {
                if (canceled.get() || finished) {
                    handle.abort();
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

        void cleanupPlateTempFile() {
            WookLiveAnalysisStorageService.deleteQuietly(plateTempFile);
        }

        long detachAndDeletePlaybackFiles() {
            Path media;
            long mediaBytes;
            Path timeline;
            long timelineBytes;
            synchronized (stateLock) {
                media = this.parkingMediaFile;
                mediaBytes = this.parkingMediaSizeBytes;
                this.parkingMediaFile = null;
                this.parkingMediaSizeBytes = 0L;
                this.mediaReady = false;
                this.mediaUrl = null;

                timeline = this.timelineFile;
                timelineBytes = this.timelineSizeBytes;
                this.timelineFile = null;
                this.timelineSizeBytes = 0L;
                this.timelineReady = false;
                this.timelineUrl = null;
            }
            long freed = 0L;
            if (media != null) {
                WookLiveAnalysisStorageService.deleteQuietly(media);
                freed += mediaBytes;
            }
            if (timeline != null) {
                WookLiveAnalysisStorageService.deleteQuietly(timeline);
                freed += timelineBytes;
            }
            // 혹시 최종 파일이 state에 연결되기 전이라면 기본 최종 경로도 정리한다.
            WookLiveAnalysisStorageService.deleteQuietly(timelineWriter.getFinalTimelinePath());
            return freed;
        }

        SessionCompleteData buildCompleteData() {
            return new SessionCompleteData(
                    status,
                    plateCompleted,
                    parkingCompleted,
                    plateQueue.totalCount(),
                    plateQueue.consumedCount(),
                    matchedCount,
                    ocrErrorCount,
                    queueEmptyCount,
                    durationMs,
                    mediaUrl,
                    timelineUrl,
                    fatalErrorCode,
                    fatalErrorMessage);
        }
    }
}
