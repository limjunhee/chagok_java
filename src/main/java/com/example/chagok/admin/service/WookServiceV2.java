package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.entity.mime.FileBody;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.BasicHttpClientConnectionManager;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.DefaultUriBuilderFactory;
import org.springframework.web.util.UriBuilder;

import com.example.chagok.admin.model.dto.WookV2Dtos.ConfidenceSnapshot;
import com.example.chagok.admin.model.dto.WookV2Dtos.ContextSeat;
import com.example.chagok.admin.model.dto.WookV2Dtos.ErrorSnapshot;
import com.example.chagok.admin.model.dto.WookV2Dtos.EventEnvelope;
import com.example.chagok.admin.model.dto.WookV2Dtos.MetricsSnapshot;
import com.example.chagok.admin.model.dto.WookV2Dtos.OperationalSaveOutcome;
import com.example.chagok.admin.model.dto.WookV2Dtos.ParkingContext;
import com.example.chagok.admin.model.dto.WookV2Dtos.ParkingPythonAnalysisOptions;
import com.example.chagok.admin.model.dto.WookV2Dtos.PersistOutcome;
import com.example.chagok.admin.model.dto.WookV2Dtos.PlatePythonAnalysisOptions;
import com.example.chagok.admin.model.dto.WookV2Dtos.PlateSlotSnapshot;
import com.example.chagok.admin.model.dto.WookV2Dtos.SavedSeatInfo;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionAnalysisOptions;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionRecordsResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.VehicleSaveRequest;
import com.example.chagok.admin.model.dto.WookV2Dtos.VehicleSaveResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.VehicleSlotSnapshot;
import com.example.chagok.admin.model.dto.WookV2Dtos.ZoneLayout;
import com.example.chagok.admin.service.WookPersistenceV2Service.AuthorizedAdmin;
import com.example.chagok.admin.service.WookPersistenceV2Service.LogOnlyPersistCommand;
import com.example.chagok.admin.service.WookPersistenceV2Service.MatchedPersistCommand;
import com.example.chagok.admin.service.WookPersistenceV2Service.OcrErrorSaveCommand;
import com.example.chagok.admin.service.WookPersistenceV2Service.OperationalSaveCommand;
import com.example.chagok.admin.service.WookPersistenceV2Service.ValidatedSeatSelection;
import com.example.chagok.admin.service.WookPersistenceV2Service.ZoneContextData;
import com.example.chagok.config.jwt.LoginUser;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class WookServiceV2 {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final long SUBSCRIBER_WAIT_MS = 5_000L;
    private static final double DEFAULT_VEHICLE_RETENTION_SEC = 1.2;
    private static final double MIN_VEHICLE_RETENTION_SEC = 1.2;
    private static final double MAX_VEHICLE_RETENTION_SEC = 3.0;
    private static final int DEFAULT_PLATE_FRAME_STEP = 2;
    private static final int MIN_PLATE_FRAME_STEP = 1;
    private static final int MAX_PLATE_FRAME_STEP = 30;
    private static final int DEFAULT_PLATE_LOST_FRAMES = 15;
    private static final int MIN_PLATE_LOST_FRAMES = 1;
    private static final int MAX_PLATE_LOST_FRAMES = 120;
    private static final int DEFAULT_PLATE_MAX_OCR_RUNS = 12;
    private static final int MIN_PLATE_MAX_OCR_RUNS = 1;
    private static final int MAX_PLATE_MAX_OCR_RUNS = 60;
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^[+-]?(\\d+(\\.\\d+)?|\\.\\d+)$");
    private static final Pattern INTEGER_PATTERN = Pattern.compile("^[+-]?\\d+$");
    private static final Set<String> VALID_ENGINES = Set.of("geometry", "slot");
    private static final Set<String> VALID_EXECUTIONS = Set.of("parallel", "sequential");
    private static final Set<String> VALID_PARKING_STATUSES = Set.of("NOT_PARKED", "PARKED", "WRONG_PARKING");

    // Spring 프로세스 시작 시 생성되며 재시작하면 변경된다.
    private final String serverInstanceId = UUID.randomUUID().toString();

    private final WookPersistenceV2Service persistenceService;
    private final DefaultUriBuilderFactory streamingUris;
    private final ConnectionConfig streamingConnectionConfig;
    private final ObjectReader eventReader;
    private final ObjectWriter eventWriter;
    private final JsonMapper jsonMapper;

    private final double baseTrackIntervalSec;
    private final double baseOcrIntervalSec;
    private final double baseParkingCheckIntervalSec;
    private final double baseStopConfirmSec;
    private final int maxActiveSessions;
    private final int maxEventsPerSession;

    private final ExecutorService coordinatorExecutor;
    private final ExecutorService streamExecutor;

    // 관리자+지점별 현재/최근 세션 1개만 보관한다 (TTL 삭제 없음, 완료 후 새 접수 성공 시에만 교체).
    private final ConcurrentHashMap<AdminBranchKey, AnalysisSession> latestByOwner = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<AdminBranchKey, Object> ownerLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AnalysisSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, CachedZoneLayout> layoutCache = new ConcurrentHashMap<>();
    private final AtomicInteger activeSessionCount = new AtomicInteger(0);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookServiceV2(
            WookPersistenceV2Service persistenceService,
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.wook-v2.read-timeout:${app.vehicle-match-api.read-timeout:PT45M}}") String readTimeout,
            @Value("${app.wook-v2.options.track-interval-sec:0.2}") double trackIntervalSec,
            @Value("${app.wook-v2.options.ocr-interval-sec:0.2}") double ocrIntervalSec,
            @Value("${app.wook-v2.options.parking-check-interval-sec:0.5}") double parkingCheckIntervalSec,
            @Value("${app.wook-v2.options.stop-confirm-sec:2.0}") double stopConfirmSec,
            @Value("${app.wook-v2.max-active-sessions:4}") int maxActiveSessions,
            @Value("${app.wook-v2.max-events-per-session:5000}") int maxEventsPerSession,
            JsonMapper jsonMapper) {
        this.persistenceService = persistenceService;
        this.jsonMapper = jsonMapper;
        this.streamingUris = new DefaultUriBuilderFactory(baseUrl);
        Duration timeout = Duration.parse(readTimeout);
        this.streamingConnectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                .setSocketTimeout(Timeout.of(timeout))
                .build();
        this.eventReader = jsonMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        this.baseTrackIntervalSec = trackIntervalSec;
        this.baseOcrIntervalSec = ocrIntervalSec;
        this.baseParkingCheckIntervalSec = parkingCheckIntervalSec;
        this.baseStopConfirmSec = stopConfirmSec;
        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        this.maxEventsPerSession = Math.max(2, maxEventsPerSession);

        this.coordinatorExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions, daemonThreadFactory("wook-v2-session-"));
        this.streamExecutor = Executors.newFixedThreadPool(
                this.maxActiveSessions * 2, daemonThreadFactory("wook-v2-stream-"));
    }

    public String getServerInstanceId() {
        return serverInstanceId;
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            MultipartFile plateVideo,
            MultipartFile parkingVideo,
            Long zoneId,
            String parkingEngine,
            String execution,
            boolean persist) {
        return createSession(
                loginUser, plateVideo, parkingVideo, zoneId, parkingEngine, execution, persist,
                null, null, null, null);
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            MultipartFile plateVideo,
            MultipartFile parkingVideo,
            Long zoneId,
            String parkingEngine,
            String execution,
            boolean persist,
            String vehicleRetentionSecRaw,
            String plateFrameStepRaw,
            String plateLostFramesRaw,
            String plateMaxOcrRunsRaw) {
        if (shuttingDown.get()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "서버가 종료 중입니다.");
        }
        if (plateVideo == null || plateVideo.isEmpty() || parkingVideo == null || parkingVideo.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "번호판 영상과 주차 영상이 모두 필요합니다.");
        }
        String normalizedEngine = normalizeChoice(parkingEngine, VALID_ENGINES, "parkingEngine");
        String normalizedExecution = normalizeChoice(execution, VALID_EXECUTIONS, "execution");
        double retentionSec = parseVehicleRetentionSec(vehicleRetentionSecRaw);
        int plateFrameStep = parseIntOption(
                plateFrameStepRaw, "plateFrameStep",
                DEFAULT_PLATE_FRAME_STEP, MIN_PLATE_FRAME_STEP, MAX_PLATE_FRAME_STEP);
        int plateLostFrames = parseIntOption(
                plateLostFramesRaw, "plateLostFrames",
                DEFAULT_PLATE_LOST_FRAMES, MIN_PLATE_LOST_FRAMES, MAX_PLATE_LOST_FRAMES);
        int plateMaxOcrRuns = parseIntOption(
                plateMaxOcrRunsRaw, "plateMaxOcrRuns",
                DEFAULT_PLATE_MAX_OCR_RUNS, MIN_PLATE_MAX_OCR_RUNS, MAX_PLATE_MAX_OCR_RUNS);

        SessionAnalysisOptions sessionOptions = new SessionAnalysisOptions(
                retentionSec, plateFrameStep, plateLostFrames, plateMaxOcrRuns);
        PlatePythonAnalysisOptions platePythonOptions = new PlatePythonAnalysisOptions(
                baseTrackIntervalSec,
                baseOcrIntervalSec,
                baseParkingCheckIntervalSec,
                baseStopConfirmSec,
                baseStopConfirmSec,
                plateFrameStep,
                plateLostFrames,
                plateMaxOcrRuns);
        ParkingPythonAnalysisOptions parkingPythonOptions = new ParkingPythonAnalysisOptions(
                baseTrackIntervalSec,
                baseOcrIntervalSec,
                baseParkingCheckIntervalSec,
                baseStopConfirmSec,
                baseStopConfirmSec,
                retentionSec,
                retentionSec);

        ZoneContextData zoneContext = persistenceService.loadAuthorizedZoneContext(loginUser, zoneId);
        AdminBranchKey ownerKey = new AdminBranchKey(zoneContext.adminId(), zoneContext.branchId());
        Object ownerLock = ownerLocks.computeIfAbsent(ownerKey, ignored -> new Object());

        synchronized (ownerLock) {
            AnalysisSession previous = latestByOwner.get(ownerKey);
            if (previous != null && !previous.isFinished()) {
                throw WookV2ApiException.alreadyRunning(previous.sessionId);
            }

            if (!tryAcquireActiveSlot()) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS, "동시 분석 작업 한도를 초과했습니다. 잠시 후 다시 시도해 주세요.");
            }

            ZoneLayout effectiveLayout = resolveLayout(zoneContext);
            Path plateTemp = null;
            Path parkingTemp = null;
            AnalysisSession newSession = null;
            boolean submitted = false;
            try {
                plateTemp = copyToTempFile("chagok-wook-v2-plate-", plateVideo);
                parkingTemp = copyToTempFile("chagok-wook-v2-parking-", parkingVideo);

                String sessionId = UUID.randomUUID().toString();
                String plateFilename = safeFilename(plateVideo.getOriginalFilename(), "plate.mp4");
                String parkingFilename = safeFilename(parkingVideo.getOriginalFilename(), "parking.mp4");
                MediaType plateMediaType = MediaTypeFactory.getMediaType(plateFilename)
                        .orElse(MediaType.APPLICATION_OCTET_STREAM);
                MediaType parkingMediaType = MediaTypeFactory.getMediaType(parkingFilename)
                        .orElse(MediaType.APPLICATION_OCTET_STREAM);

                newSession = new AnalysisSession(
                        sessionId,
                        serverInstanceId,
                        zoneContext,
                        normalizedEngine,
                        normalizedExecution,
                        persist,
                        sessionOptions,
                        platePythonOptions,
                        parkingPythonOptions,
                        effectiveLayout,
                        plateTemp,
                        plateFilename,
                        plateMediaType,
                        parkingTemp,
                        parkingFilename,
                        parkingMediaType,
                        maxEventsPerSession);

                synchronized (newSession.stateLock) {
                    Map<String, Object> startData = new LinkedHashMap<>();
                    startData.put("zone_id", zoneContext.zoneId());
                    startData.put("branch_id", zoneContext.branchId());
                    startData.put("parking_engine", normalizedEngine);
                    startData.put("execution", normalizedExecution);
                    startData.put("persist", persist);
                    startData.put("layout_reused", effectiveLayout != null);
                    startData.put("server_instance_id", serverInstanceId);
                    startData.put("analysisOptions", sessionOptions);
                    newSession.emitSpringEvent("session_started", null, startData);
                }

                sessions.put(sessionId, newSession);
                latestByOwner.put(ownerKey, newSession);

                AnalysisSession taskSession = newSession;
                newSession.coordinatorFuture = coordinatorExecutor.submit(() -> runSession(taskSession));
                submitted = true;

                if (previous != null) {
                    sessions.remove(previous.sessionId, previous);
                    previous.retireAfterReplacement();
                }
                // 이전 취소 세션 등 동일 소유자의 종료 세션도 메모리에서 정리한다.
                String acceptedSessionId = newSession.sessionId;
                sessions.entrySet().removeIf(entry -> {
                    AnalysisSession old = entry.getValue();
                    if (!old.sessionId.equals(acceptedSessionId)
                            && old.ownerAdminId.equals(ownerKey.adminId())
                            && old.branchId.equals(ownerKey.branchId())
                            && old.isFinished()) {
                        old.retireAfterReplacement();
                        return true;
                    }
                    return false;
                });

                return new SessionAcceptedResponse(sessionId, "ACCEPTED", serverInstanceId, sessionOptions);
            } catch (IOException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "업로드 영상을 임시 저장하지 못했습니다.", e);
            } finally {
                if (!submitted) {
                    if (newSession != null) {
                        sessions.remove(newSession.sessionId, newSession);
                        if (previous != null) {
                            latestByOwner.put(ownerKey, previous);
                        } else {
                            latestByOwner.remove(ownerKey, newSession);
                        }
                        releaseActiveSlotOnce(newSession);
                    } else {
                        activeSessionCount.decrementAndGet();
                    }
                    deleteQuietly(plateTemp);
                    deleteQuietly(parkingTemp);
                }
            }
        }
    }

    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        AnalysisSession session = requireOwnedSession(loginUser, sessionId);
        AdminBranchKey ownerKey = new AdminBranchKey(session.ownerAdminId, session.branchId);
        Object ownerLock = ownerLocks.computeIfAbsent(ownerKey, ignored -> new Object());

        boolean performedCancel = false;
        String resultingStatus;
        LocalDateTime resultingCompletedAt;

        synchronized (ownerLock) {
            synchronized (session.stateLock) {
                if (session.canceled.get()) {
                    // 멱등 취소 응답
                    return new SessionCancelResponse(session.sessionId, "CANCELED", true, session.completedAt);
                }
                if (session.finished) {
                    // 이미 정상 종료된 세션을 취소로 뒤집지 않는다.
                    return new SessionCancelResponse(session.sessionId, session.status, false, session.completedAt);
                }

                session.canceled.set(true);
                session.status = "CANCELED";
                if ("WAITING".equals(session.plateStatus) || "RUNNING".equals(session.plateStatus)) {
                    session.plateStatus = "CANCELED";
                }
                if ("WAITING".equals(session.parkingStatus) || "RUNNING".equals(session.parkingStatus)) {
                    session.parkingStatus = "CANCELED";
                }
                session.plateQueue.clear();
                session.vehicleQueue.clear();
                session.pendingParkingByVehicleId.clear();
                session.completedAt = LocalDateTime.now(SEOUL);
                session.completedNanos = System.nanoTime();
                if (session.sessionStartNanos != null) {
                    session.totalElapsedMs = nanosToMs(session.completedNanos - session.sessionStartNanos);
                }

                Map<String, Object> completeData = new LinkedHashMap<>();
                completeData.put("status", "CANCELED");
                completeData.put("canceled", true);
                completeData.put("execution", session.execution);
                completeData.put("parking_engine", session.parkingEngine);
                completeData.put("persist", session.persist);
                completeData.put("metrics", session.buildMetrics());
                session.emitSpringEvent("complete", null, completeData);

                // latest 조회로 취소된 세션이 활성 분석으로 복원되지 않게 제거한다.
                latestByOwner.remove(ownerKey, session);
                releaseActiveSlotOnce(session);

                performedCancel = true;
                resultingStatus = session.status;
                resultingCompletedAt = session.completedAt;
            }
        }

        if (performedCancel) {
            // Future.cancel에만 의존하지 않고 두 Python HTTP 요청·응답·클라이언트를 직접 즉시 종료한다.
            session.abortBothUpstreams();
            session.cancelFutures();
            session.cleanupTempFiles();
        }

        return new SessionCancelResponse(session.sessionId, resultingStatus, performedCancel, resultingCompletedAt);
    }

    public Optional<SessionStatusResponse> getLatestSession(LoginUser loginUser, Long branchId) {
        AuthorizedAdmin admin = persistenceService.resolveAuthorizedAdmin(loginUser, branchId);
        AnalysisSession session = latestByOwner.get(new AdminBranchKey(admin.adminId(), admin.branchId()));
        if (session == null || session.canceled.get()) {
            return Optional.empty();
        }
        synchronized (session.stateLock) {
            if (session.canceled.get()) {
                return Optional.empty();
            }
            return Optional.of(session.toStatusResponse());
        }
    }

    public SessionStatusResponse getSessionStatus(LoginUser loginUser, String sessionId) {
        AnalysisSession session = requireOwnedSession(loginUser, sessionId);
        synchronized (session.stateLock) {
            return session.toStatusResponse();
        }
    }

    public void streamEvents(LoginUser loginUser, String sessionId, long after, HttpServletResponse response) {
        if (after < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "after는 0 이상이어야 합니다.");
        }
        AnalysisSession session = requireOwnedSession(loginUser, sessionId);

        synchronized (session.eventLogLock) {
            if (session.retired) {
                throw WookV2ApiException.sessionNotFound();
            }
            if (session.lastEventSeq > after) {
                long oldestSeq = session.eventLog.isEmpty()
                        ? session.lastEventSeq + 1
                        : session.eventLog.get(0).eventSeq();
                if (after + 1 < oldestSeq) {
                    throw WookV2ApiException.eventHistoryTruncated(
                            session.sessionId, after, oldestSeq, session.lastEventSeq);
                }
            }
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-ndjson;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        try {
            response.flushBuffer();
        } catch (IOException disconnected) {
            return;
        }
        streamSessionEvents(session, after, response);
    }

    public SessionRecordsResponse getSessionRecords(LoginUser loginUser, String sessionId) {
        AnalysisSession session = sessions.get(sessionId);
        Long ownerAdminId = session == null ? null : session.ownerAdminId;
        Long branchId = session == null ? null : session.branchId;
        Map<String, ConfidenceSnapshot> confidenceByVehicleId = Map.of();
        if (session != null) {
            synchronized (session.stateLock) {
                Map<String, ConfidenceSnapshot> copy = new LinkedHashMap<>();
                for (VehicleSlot slot : session.vehicleSlotsById.values()) {
                    if (slot.confidence != null) {
                        copy.put(slot.analysisVehicleId, slot.confidence);
                    }
                }
                confidenceByVehicleId = copy;
            }
        }
        return persistenceService.getSessionRecordsFromDb(
                loginUser, sessionId, ownerAdminId, branchId, confidenceByVehicleId);
    }

    public VehicleSaveResponse saveVehicle(
            LoginUser loginUser,
            String sessionId,
            String analysisVehicleId,
            VehicleSaveRequest request) {
        if (request == null || request.expectedVersion() == null || request.expectedVersion() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expected_version은 1 이상의 정수여야 합니다.");
        }
        int expectedVersion = request.expectedVersion();
        AnalysisSession session = requireOwnedSession(loginUser, sessionId);

        synchronized (session.manualSaveLock) {
            OperationalSaveCommand normalCommand = null;
            OcrErrorSaveCommand ocrCommand = null;
            Long existingSavedRecordId = null;
            Long existingSavedSeatId = null;
            String existingSaveStatus = null;

            synchronized (session.stateLock) {
                if (session.canceled.get()) {
                    throw WookV2ApiException.analysisCanceled(session.sessionId);
                }
                VehicleSlot vehicle = session.vehicleSlotsById.get(analysisVehicleId);
                if (vehicle == null) {
                    throw new WookV2ApiException(
                            HttpStatus.NOT_FOUND, "ANALYSIS_VEHICLE_NOT_FOUND", "분석 차량을 찾을 수 없습니다.");
                }
                if (vehicle.latestVersion <= 0) {
                    throw WookV2ApiException.savePreconditionFailed("확정된 주차 상태가 없어 저장할 수 없습니다.");
                }
                if (vehicle.latestVersion != expectedVersion) {
                    throw WookV2ApiException.staleVersion(expectedVersion, vehicle.latestVersion);
                }

                // 동일 session/vehicle/version 중복 저장은 멱등 처리한다.
                if (vehicle.savedVersion != null
                        && vehicle.savedVersion == expectedVersion
                        && ("SAVED".equals(vehicle.saveStatus)
                                || "UPDATED".equals(vehicle.saveStatus)
                                || "LOG_ONLY".equals(vehicle.saveStatus))) {
                    existingSavedRecordId = vehicle.recordId;
                    existingSavedSeatId = vehicle.savedSeatId != null
                            ? vehicle.savedSeatId
                            : (vehicle.seatIds.size() == 1 ? vehicle.seatIds.get(0) : null);
                    existingSaveStatus = vehicle.saveStatus;
                } else {
                    if ("MATCHED".equals(vehicle.matchStatus)
                            && "OK".equals(vehicle.ocrStatus)
                            && vehicle.plate != null
                            && !vehicle.plate.isBlank()) {
                        validateConfirmedSingleSeat(session, vehicle);
                        normalCommand = new OperationalSaveCommand(
                                session.sessionId,
                                session.ownerAdminId,
                                session.branchId,
                                session.zoneId,
                                vehicle.analysisVehicleId,
                                vehicle.entryOrder,
                                vehicle.initialTrackId,
                                vehicle.plate,
                                vehicle.seatIds.get(0),
                                vehicle.seatNos.get(0),
                                expectedVersion,
                                vehicle.lastVideoTimeSec);
                    } else if ("OCR_ERROR".equals(vehicle.matchStatus)
                            || "OCR_ERROR".equals(vehicle.ocrStatus)) {
                        validateConfirmedSingleSeat(session, vehicle);
                        ocrCommand = new OcrErrorSaveCommand(
                                session.sessionId,
                                session.ownerAdminId,
                                session.branchId,
                                session.zoneId,
                                vehicle.analysisVehicleId,
                                vehicle.entryOrder,
                                vehicle.initialTrackId,
                                vehicle.parkingStatus,
                                vehicle.seatIds.get(0),
                                vehicle.seatNos.get(0),
                                expectedVersion,
                                vehicle.lastVideoTimeSec);
                    } else {
                        throw WookV2ApiException.savePreconditionFailed(
                                "매칭 완료(MATCHED) 또는 OCR 실패(OCR_ERROR) 차량만 저장할 수 있습니다.");
                    }
                }
            }

            if (normalCommand == null && ocrCommand == null) {
                OperationalSaveOutcome verified = persistenceService.verifyExistingOperationalSave(
                        session.sessionId,
                        analysisVehicleId,
                        session.branchId,
                        session.zoneId,
                        existingSavedRecordId,
                        existingSavedSeatId,
                        existingSaveStatus);
                if (verified != null) {
                    return new VehicleSaveResponse(
                            session.sessionId,
                            analysisVehicleId,
                            expectedVersion,
                            verified.analysisRecordId(),
                            verified.recordId(),
                            verified.vehicleId(),
                            verified.saveStatus(),
                            verified.zoneId(),
                            new SavedSeatInfo(verified.seatId(), verified.seatNo(), verified.occupancyStatus()));
                }
                // DB 행이 외부에서 삭제된 예외 케이스라면 조건을 재검증해 다시 저장한다.
                synchronized (session.stateLock) {
                    if (session.canceled.get()) {
                        throw WookV2ApiException.analysisCanceled(session.sessionId);
                    }
                    VehicleSlot vehicle = session.vehicleSlotsById.get(analysisVehicleId);
                    validateConfirmedSingleSeat(session, vehicle);
                    if ("MATCHED".equals(vehicle.matchStatus)) {
                        normalCommand = new OperationalSaveCommand(
                                session.sessionId, session.ownerAdminId, session.branchId, session.zoneId,
                                vehicle.analysisVehicleId, vehicle.entryOrder, vehicle.initialTrackId,
                                vehicle.plate, vehicle.seatIds.get(0), vehicle.seatNos.get(0),
                                expectedVersion, vehicle.lastVideoTimeSec);
                    } else {
                        ocrCommand = new OcrErrorSaveCommand(
                                session.sessionId, session.ownerAdminId, session.branchId, session.zoneId,
                                vehicle.analysisVehicleId, vehicle.entryOrder, vehicle.initialTrackId,
                                vehicle.parkingStatus, vehicle.seatIds.get(0), vehicle.seatNos.get(0),
                                expectedVersion, vehicle.lastVideoTimeSec);
                    }
                }
            }

            // DB 트랜잭션이 실제로 커밋된 뒤에만 메모리 상태와 성공 이벤트를 갱신한다.
            OperationalSaveOutcome outcome = (normalCommand != null)
                    ? persistenceService.saveOperationalVehicleParking(normalCommand)
                    : persistenceService.saveOcrErrorVehicleHistory(ocrCommand);

            synchronized (session.stateLock) {
                VehicleSlot vehicle = session.vehicleSlotsById.get(analysisVehicleId);
                if (vehicle != null) {
                    vehicle.analysisRecordId = outcome.analysisRecordId();
                    vehicle.recordId = outcome.recordId();
                    vehicle.vehicleId = outcome.vehicleId();
                    vehicle.savedVersion = expectedVersion;
                    vehicle.savedSeatId = outcome.seatId();
                    vehicle.saveStatus = outcome.saveStatus();
                    vehicle.saveReason = "LOG_ONLY".equals(outcome.saveStatus())
                            ? "OCR_ERROR_MANUAL: 번호판 인식 실패로 분석 이력만 수동 저장했습니다."
                            : "OPERATIONAL_" + outcome.saveStatus() + "_OCCUPIED";
                    emitRecordSaved(
                            session,
                            vehicle.analysisVehicleId,
                            outcome.analysisRecordId(),
                            outcome.recordId(),
                            outcome.vehicleId(),
                            outcome.saveStatus(),
                            vehicle.saveReason,
                            vehicle.lastVideoTimeSec);
                }
            }

            return new VehicleSaveResponse(
                    session.sessionId,
                    analysisVehicleId,
                    expectedVersion,
                    outcome.analysisRecordId(),
                    outcome.recordId(),
                    outcome.vehicleId(),
                    outcome.saveStatus(),
                    outcome.zoneId(),
                    new SavedSeatInfo(outcome.seatId(), outcome.seatNo(), outcome.occupancyStatus()));
        }
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        for (AnalysisSession session : sessions.values()) {
            session.canceled.set(true);
            session.abortBothUpstreams();
            session.cancelFutures();
            session.wakeSubscribers();
            session.cleanupTempFiles();
        }
        sessions.clear();
        latestByOwner.clear();
        coordinatorExecutor.shutdownNow();
        streamExecutor.shutdownNow();
    }

    private void validateConfirmedSingleSeat(AnalysisSession session, VehicleSlot vehicle) {
        if (!"PARKED".equals(vehicle.parkingStatus)) {
            throw WookV2ApiException.savePreconditionFailed("주차 완료(PARKED) 상태의 차량만 저장할 수 있습니다.");
        }
        if (vehicle.seatValidationError != null) {
            throw WookV2ApiException.savePreconditionFailed("주차면 검증 오류로 저장할 수 없습니다: " + vehicle.seatValidationError);
        }
        if (vehicle.seatIds == null || vehicle.seatIds.size() != 1) {
            throw WookV2ApiException.savePreconditionFailed("단일 주차면(seat_id)이 확정된 차량만 저장할 수 있습니다.");
        }
        Long targetSeatId = vehicle.seatIds.get(0);
        if (!session.zoneSeatsById.containsKey(targetSeatId)) {
            throw WookV2ApiException.savePreconditionFailed("요청 구역에 속하지 않은 주차면입니다.");
        }
        if (!session.activeSeatIds.contains(targetSeatId)) {
            throw WookV2ApiException.savePreconditionFailed("비활성화된 주차면에는 저장할 수 없습니다.");
        }
    }

    private void streamSessionEvents(AnalysisSession session, long after, HttpServletResponse response) {
        long cursor = after;
        while (!shuttingDown.get()) {
            List<EventEnvelope> batch = new ArrayList<>();
            boolean done;
            synchronized (session.eventLogLock) {
                if (session.retired) {
                    return;
                }
                for (EventEnvelope event : session.eventLog) {
                    if (event.eventSeq() > cursor) {
                        batch.add(event);
                    }
                }
                if (batch.isEmpty()) {
                    if (session.finished) {
                        break;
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
                for (EventEnvelope event : batch) {
                    byte[] json = eventWriter.writeValueAsBytes(event);
                    out.write(json);
                    out.write('\n');
                }
                response.flushBuffer();
            } catch (IOException clientDisconnected) {
                // 구독 연결 종료는 백그라운드 분석을 취소하지 않는다.
                return;
            }

            if (done) {
                return;
            }
        }
    }

    private void runSession(AnalysisSession session) {
        try {
            synchronized (session.stateLock) {
                if (session.canceled.get() || session.finished) {
                    return;
                }
                session.status = "RUNNING";
                session.sessionStartNanos = System.nanoTime();
            }

            String plateOptionsJson = writeJson(session.platePythonOptions);
            String parkingOptionsJson = writeJson(session.parkingPythonOptions);
            String contextJson = writeJson(new ParkingContext(
                    session.zoneId, session.zoneSeats, session.initialLayout));

            if ("sequential".equals(session.execution)) {
                if (!session.canceled.get()) {
                    runPlateStream(session, plateOptionsJson);
                }
                if (!session.canceled.get()) {
                    runParkingStream(session, contextJson, parkingOptionsJson);
                }
            } else {
                // 두 Python 분석 요청을 서로 독립적인 비동기 작업으로 즉시 동시 시작한다.
                CompletableFuture<Void> plateFuture = CompletableFuture.runAsync(
                        () -> runPlateStream(session, plateOptionsJson), streamExecutor);
                CompletableFuture<Void> parkingFuture = CompletableFuture.runAsync(
                        () -> runParkingStream(session, contextJson, parkingOptionsJson), streamExecutor);
                session.plateFuture = plateFuture;
                session.parkingFuture = parkingFuture;
                CompletableFuture.allOf(plateFuture, parkingFuture).join();
            }

            if (!session.canceled.get()) {
                finalizeSession(session);
            }
        } catch (Throwable unexpected) {
            if (!session.canceled.get()) {
                log.error("V2 분석 세션 처리 중 예기치 못한 오류: sessionId={}", session.sessionId, unexpected);
                synchronized (session.stateLock) {
                    if (!session.canceled.get() && !session.finished) {
                        recordSpringError(session, "session", "INTERNAL_ERROR",
                                unexpected.getMessage() == null ? "내부 처리 오류가 발생했습니다." : unexpected.getMessage(), true);
                    }
                }
                finalizeSession(session);
            }
        } finally {
            session.abortBothUpstreams();
            session.ensureFinished();
            session.cleanupTempFiles();
            releaseActiveSlotOnce(session);
        }
    }

    private void runPlateStream(AnalysisSession session, String optionsJson) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.finished) {
                return;
            }
            session.plateStatus = "RUNNING";
        }
        long startNanos = System.nanoTime();
        try {
            streamFromPython(
                    session,
                    "plate",
                    uri -> uri.path("/wook-analysis/v2/plate").build(),
                    builder -> {
                        builder.addPart("file", new FileBody(
                                session.plateTempFile.toFile(),
                                ContentType.parse(session.plateMediaType.toString()),
                                session.plateFilename));
                        builder.addTextBody("session_id", session.sessionId, ContentType.TEXT_PLAIN.withCharset(UTF_8));
                        builder.addTextBody("options", optionsJson, ContentType.APPLICATION_JSON.withCharset(UTF_8));
                    });
        } finally {
            double elapsedMs = nanosToMs(System.nanoTime() - startNanos);
            synchronized (session.stateLock) {
                session.plateElapsedMs = elapsedMs;
                if ("RUNNING".equals(session.plateStatus)) {
                    session.plateStatus = session.canceled.get() ? "CANCELED" : "FAILED";
                }
            }
        }
    }

    private void runParkingStream(AnalysisSession session, String contextJson, String optionsJson) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.finished) {
                return;
            }
            session.parkingStatus = "RUNNING";
        }
        long startNanos = System.nanoTime();
        try {
            streamFromPython(
                    session,
                    "parking",
                    uri -> uri.path("/wook-analysis/v2/parking").build(),
                    builder -> {
                        builder.addPart("file", new FileBody(
                                session.parkingTempFile.toFile(),
                                ContentType.parse(session.parkingMediaType.toString()),
                                session.parkingFilename));
                        builder.addTextBody("session_id", session.sessionId, ContentType.TEXT_PLAIN.withCharset(UTF_8));
                        builder.addTextBody("parking_engine", session.parkingEngine, ContentType.TEXT_PLAIN.withCharset(UTF_8));
                        builder.addTextBody("context", contextJson, ContentType.APPLICATION_JSON.withCharset(UTF_8));
                        builder.addTextBody("options", optionsJson, ContentType.APPLICATION_JSON.withCharset(UTF_8));
                    });
        } finally {
            double elapsedMs = nanosToMs(System.nanoTime() - startNanos);
            synchronized (session.stateLock) {
                session.parkingElapsedMs = elapsedMs;
                if ("RUNNING".equals(session.parkingStatus)) {
                    session.parkingStatus = session.canceled.get() ? "CANCELED" : "FAILED";
                }
            }
        }
    }

    private void streamFromPython(
            AnalysisSession session,
            String source,
            Function<UriBuilder, URI> endpoint,
            java.util.function.Consumer<MultipartEntityBuilder> multipartPopulator) {
        if (session.canceled.get()) {
            return;
        }
        CloseableHttpClient client = openStreamingClient();
        HttpPost request = new HttpPost(endpoint.apply(streamingUris.builder()));
        session.registerClient(client);
        session.registerRequest(request);
        if (session.canceled.get()) {
            session.unregisterRequest(request);
            session.unregisterClient(client);
            request.cancel();
            client.close(CloseMode.IMMEDIATE);
            return;
        }

        CloseableHttpResponse response = null;
        try {
            request.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_NDJSON_VALUE);
            request.setHeader(HttpHeaders.CONNECTION, "close");

            MultipartEntityBuilder multipart = MultipartEntityBuilder.create().setCharset(UTF_8);
            multipartPopulator.accept(multipart);
            request.setEntity(multipart.build());

            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            session.registerResponse(response);
            if (session.canceled.get()) {
                return;
            }

            int status = response.getCode();
            var contentTypeHeader = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            String contentType = contentTypeHeader == null ? null : contentTypeHeader.getValue();
            var entity = response.getEntity();
            InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();

            if (status != HttpStatus.OK.value()) {
                String snippet = readShortBody(body);
                handleSourceFailure(session, source, "UPSTREAM_HTTP_" + status,
                        "Python " + source + " 분석 요청 실패 (HTTP " + status + ")"
                                + (snippet.isBlank() ? "" : ": " + snippet));
                return;
            }
            if (!isNdjson(contentType)) {
                handleSourceFailure(session, source, "INVALID_CONTENT_TYPE",
                        "Python " + source + " 응답 형식이 application/x-ndjson이 아닙니다: " + contentType);
                return;
            }

            readNdjsonEvents(session, source, body);
        } catch (IOException exception) {
            if (session.canceled.get()) {
                return;
            }
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
            boolean isTimeout = cause instanceof SocketTimeoutException;
            handleSourceFailure(
                    session,
                    source,
                    isTimeout ? "UPSTREAM_TIMEOUT" : "UPSTREAM_IO_ERROR",
                    isTimeout
                            ? "Python " + source + " 분석 서버 응답 시간이 초과됐습니다."
                            : "Python " + source + " 분석 서버와 통신 중 오류가 발생했습니다: " + cause.getMessage());
        } catch (IllegalArgumentException invalidEvent) {
            if (session.canceled.get()) {
                return;
            }
            handleSourceFailure(session, source, "INVALID_EVENT", invalidEvent.getMessage());
        } finally {
            if (response != null) {
                session.unregisterResponse(response);
                response.close(CloseMode.IMMEDIATE);
            }
            session.unregisterRequest(request);
            session.unregisterClient(client);
            client.close(CloseMode.IMMEDIATE);
        }
    }

    private void readNdjsonEvents(AnalysisSession session, String expectedSource, InputStream body)
            throws IOException {
        var input = new BufferedInputStream(body);
        boolean completed = false;
        boolean failed = false;
        while (!session.canceled.get()) {
            String rawLine = readLineUtf8(input);
            if (rawLine == null) {
                break;
            }
            if (rawLine.isBlank()) {
                continue;
            }
            JsonNode event;
            try {
                event = eventReader.readTree(rawLine);
            } catch (JacksonException e) {
                throw new IllegalArgumentException("Python " + expectedSource + " NDJSON 파싱 오류: " + e.getMessage(), e);
            }
            if (event == null || !event.isObject()) {
                throw new IllegalArgumentException("Python " + expectedSource + " 이벤트가 JSON 객체가 아닙니다.");
            }
            String eventSessionId = event.path("session_id").asString("");
            if (!session.sessionId.equals(eventSessionId)) {
                throw new IllegalArgumentException("Python 이벤트의 session_id가 일치하지 않습니다.");
            }
            String source = event.path("source").asString("");
            if (!expectedSource.equals(source)) {
                throw new IllegalArgumentException("Python 이벤트의 source가 일치하지 않습니다: " + source);
            }
            JsonNode seqNode = event.path("seq");
            if (!seqNode.isIntegralNumber()) {
                throw new IllegalArgumentException("Python 이벤트의 seq가 정수가 아닙니다.");
            }
            long seq = seqNode.asLong();
            String type = event.path("type").asString("");
            if (type.isBlank()) {
                throw new IllegalArgumentException("Python 이벤트의 type이 비어 있습니다.");
            }
            JsonNode videoTimeNode = event.path("video_time_sec");
            Double videoTimeSec = videoTimeNode.isNumber() ? videoTimeNode.asDouble() : null;
            JsonNode data = event.path("data");
            if (data.isMissingNode() || data.isNull()) {
                data = jsonMapper.createObjectNode();
            } else if (!data.isObject()) {
                throw new IllegalArgumentException("Python 이벤트의 data가 JSON 객체가 아닙니다.");
            }

            StreamAction action = processPythonEvent(session, expectedSource, seq, type, videoTimeSec, data);
            if (action == StreamAction.COMPLETED) {
                completed = true;
                break;
            }
            if (action == StreamAction.FAILED || action == StreamAction.CANCELED) {
                failed = true;
                break;
            }
        }

        if (!completed && !failed && !session.canceled.get()) {
            handleSourceFailure(session, expectedSource, "UNEXPECTED_EOF",
                    "Python " + expectedSource + " 스트림이 source_complete 없이 종료되었습니다.");
        }
    }

    private StreamAction processPythonEvent(
            AnalysisSession session,
            String source,
            long seq,
            String type,
            Double videoTimeSec,
            JsonNode data) {
        synchronized (session.stateLock) {
            // 취소가 확정되었거나 이미 종료된 세션에 뒤늦게 도착한 이벤트는 모두 무시한다.
            if (session.canceled.get() || session.finished) {
                return StreamAction.CANCELED;
            }

            Set<Long> seen = "plate".equals(source) ? session.seenPlateSeqs : session.seenParkingSeqs;
            if (!seen.add(seq)) {
                return StreamAction.CONTINUE;
            }

            long nowNanos = System.nanoTime();
            if (session.firstEventNanos == null && session.sessionStartNanos != null) {
                session.firstEventNanos = nowNanos;
            }

            switch (type) {
                case "plate_result" -> handlePlateResult(session, source, seq, videoTimeSec, data);
                case "vehicle_entered" -> handleVehicleEntered(session, source, seq, videoTimeSec, data);
                case "parking_changed" -> handleParkingChanged(session, source, seq, videoTimeSec, data);
                case "layout_ready" -> {
                    session.emitForwardedEvent(source, seq, type, videoTimeSec, data);
                    if (!handleLayoutReady(session, data)) {
                        markSourceStatus(session, source, "FAILED");
                        return StreamAction.FAILED;
                    }
                }
                case "metrics" -> {
                    session.emitForwardedEvent(source, seq, type, videoTimeSec, data);
                    session.pythonMetrics.put(source, data);
                }
                case "source_complete" -> {
                    session.emitForwardedEvent(source, seq, type, videoTimeSec, data);
                    // source_complete 요약으로 차량이나 번호판을 다시 큐에 넣지 않는다.
                    markSourceStatus(session, source, "COMPLETED");
                    return StreamAction.COMPLETED;
                }
                case "error" -> {
                    session.emitForwardedEvent(source, seq, type, videoTimeSec, data);
                    String stage = data.path("stage").asString(source);
                    String code = data.path("code").asString("PYTHON_ERROR");
                    String message = data.path("message").asString("Python 분석 오류");
                    boolean fatal = data.path("fatal").asBoolean(true);
                    session.errors.add(new ErrorSnapshot(source, stage, code, message, fatal));
                    if (fatal) {
                        // 실패한 소스만 종료 처리하고 다른 소스의 정상 결과는 계속 수신한다.
                        markSourceStatus(session, source, "FAILED");
                        return StreamAction.FAILED;
                    }
                }
                default -> {
                    // 알 수 없는 부가 이벤트는 전달만 하고 상태는 유지한다.
                    session.emitForwardedEvent(source, seq, type, videoTimeSec, data);
                }
            }
            return StreamAction.CONTINUE;
        }
    }

    private void handlePlateResult(
            AnalysisSession session, String source, long seq, Double videoTimeSec, JsonNode data) {
        JsonNode orderNode = data.path("entry_order");
        int entryOrder = orderNode.isIntegralNumber() && orderNode.asInt() >= 1
                ? orderNode.asInt()
                : session.plateResults.size() + 1;

        // 중복 제거 키는 번호판 문자열이나 null을 사용하지 않고 탐지 식별자 또는 entry_order를 사용한다.
        String detectionId = extractOptionalId(data, "detection_id", "plate_detection_id", "plate_id", "track_id");
        String dedupeKey = detectionId != null ? "det:" + detectionId : "order:" + entryOrder;
        if (!session.seenPlateDetectionKeys.add(dedupeKey)) {
            return;
        }

        session.emitForwardedEvent(source, seq, "plate_result", videoTimeSec, data);

        JsonNode plateNode = data.path("plate");
        String rawPlate = (plateNode.isNull() || plateNode.isMissingNode()) ? null : plateNode.asString(null);
        String normalizedPlate = rawPlate == null ? null : rawPlate.replace(" ", "").trim();
        if (normalizedPlate != null && normalizedPlate.isBlank()) {
            normalizedPlate = null;
        }

        String rawOcr = data.path("ocr_status").asString("OCR_ERROR").trim().toUpperCase(Locale.ROOT);
        String ocrStatus = ("OK".equals(rawOcr) && normalizedPlate != null) ? "OK" : "OCR_ERROR";
        if (!"OK".equals(ocrStatus)) {
            normalizedPlate = null;
        }

        ConfidenceSnapshot plateConfidence = parseConfidence(data.path("confidence"));
        PlateQueueItem plateItem = new PlateQueueItem(
                detectionId != null ? detectionId : "plate-" + entryOrder + "-" + seq,
                entryOrder,
                normalizedPlate,
                ocrStatus,
                videoTimeSec,
                plateConfidence);
        session.plateResults.add(plateItem);
        session.plateQueue.addLast(plateItem);

        if (session.vehicleQueue.isEmpty()) {
            emitMatchResult(
                    session, entryOrder, null, null, normalizedPlate, ocrStatus, "PENDING", videoTimeSec, plateConfidence);
            return;
        }

        drainMatchQueues(session, videoTimeSec);
    }

    private void handleVehicleEntered(
            AnalysisSession session, String source, long seq, Double videoTimeSec, JsonNode data) {
        String analysisVehicleId = extractOptionalId(data, "analysis_vehicle_id");
        if (analysisVehicleId == null || analysisVehicleId.isBlank()) {
            session.emitForwardedEvent(source, seq, "vehicle_entered", videoTimeSec, data);
            recordSpringError(session, "parking", "INVALID_VEHICLE_ENTERED",
                    "vehicle_entered의 analysis_vehicle_id가 비어 있습니다.", false);
            return;
        }
        // 차량 단위 식별자(analysis_vehicle_id) 기준으로 중복 진입을 차단한다.
        if (session.vehicleSlotsById.containsKey(analysisVehicleId)) {
            return;
        }

        session.emitForwardedEvent(source, seq, "vehicle_entered", videoTimeSec, data);

        JsonNode orderNode = data.path("entry_order");
        int entryOrder = orderNode.isIntegralNumber() && orderNode.asInt() >= 1
                ? orderNode.asInt()
                : session.vehicleList.size() + 1;

        // Python car_seg/ByteTrack은 initial_track_id를 정수(int)로 송신하므로 정수·문자열을 모두 안전하게 수용한다.
        String initialTrackId = extractOptionalId(data, "initial_track_id");
        ConfidenceSnapshot vehicleConfidence = parseConfidence(data.path("confidence"));

        VehicleSlot vehicle = new VehicleSlot(
                session.sessionId, entryOrder, analysisVehicleId, initialTrackId, videoTimeSec, vehicleConfidence);
        session.vehicleList.add(vehicle);
        session.vehicleSlotsById.put(analysisVehicleId, vehicle);
        session.vehicleQueue.addLast(vehicle);

        PendingParkingEvent buffered = session.pendingParkingByVehicleId.remove(analysisVehicleId);
        if (buffered != null) {
            applyParkingUpdateToVehicle(session, vehicle, buffered.version, buffered.parkingStatus,
                    buffered.seatIds, buffered.seatNos, buffered.videoTimeSec, buffered.confidence, false);
        }

        if (session.plateQueue.isEmpty()) {
            emitMatchResult(
                    session, entryOrder, analysisVehicleId, initialTrackId, null, null, "PENDING",
                    videoTimeSec, vehicle.confidence);
            return;
        }

        drainMatchQueues(session, videoTimeSec);
    }

    /**
     * 두 FIFO 큐(번호판 큐, 주차 차량 큐)가 모두 비어 있지 않은 동안
     * 양쪽 head를 하나씩 꺼내 즉시 매칭한다.
     * entry_order 숫자, 추적 ID, 영상 시각 일치 같은 추가 조건은 두지 않는다.
     */
    private void drainMatchQueues(AnalysisSession session, Double videoTimeSec) {
        while (!session.plateQueue.isEmpty() && !session.vehicleQueue.isEmpty()) {
            PlateQueueItem plateItem = session.plateQueue.pollFirst();
            VehicleSlot vehicle = session.vehicleQueue.pollFirst();
            pairPlateAndVehicle(session, plateItem, vehicle, videoTimeSec);
        }
    }

    private void handleParkingChanged(
            AnalysisSession session, String source, long seq, Double videoTimeSec, JsonNode data) {
        String analysisVehicleId = extractOptionalId(data, "analysis_vehicle_id");
        JsonNode versionNode = data.path("version");
        String parkingStatus = data.path("parking_status").asString("").trim().toUpperCase(Locale.ROOT);
        if (analysisVehicleId == null || analysisVehicleId.isBlank()
                || !versionNode.isIntegralNumber() || versionNode.asInt() < 1
                || !VALID_PARKING_STATUSES.contains(parkingStatus)) {
            session.emitForwardedEvent(source, seq, "parking_changed", videoTimeSec, data);
            recordSpringError(session, "parking", "INVALID_PARKING_CHANGED",
                    "parking_changed 이벤트 형식이 올바르지 않습니다.", false);
            return;
        }
        int version = versionNode.asInt();
        List<Long> seatIds = readLongArray(data.path("seat_ids"));
        List<String> seatNos = readStringArray(data.path("seat_nos"));
        ConfidenceSnapshot parkingConfidence = parseConfidence(data.path("confidence"));

        if (session.firstParkingNanos == null && session.sessionStartNanos != null) {
            session.firstParkingNanos = System.nanoTime();
        }

        VehicleSlot vehicle = session.vehicleSlotsById.get(analysisVehicleId);
        if (vehicle == null) {
            PendingParkingEvent existing = session.pendingParkingByVehicleId.get(analysisVehicleId);
            if (existing == null || version > existing.version) {
                session.emitForwardedEvent(source, seq, "parking_changed", videoTimeSec, data);
                ConfidenceSnapshot mergedPending = existing == null
                        ? parkingConfidence
                        : mergeParkingConfidence(existing.confidence, parkingConfidence);
                session.pendingParkingByVehicleId.put(analysisVehicleId,
                        new PendingParkingEvent(version, parkingStatus, seatIds, seatNos, videoTimeSec, mergedPending));
            }
            return;
        }

        if (version <= vehicle.latestVersion) {
            return;
        }

        session.emitForwardedEvent(source, seq, "parking_changed", videoTimeSec, data);
        // 후속 parking_changed는 기존 차량 상태만 갱신하며 큐에 다시 넣거나 번호판을 재소비하지 않는다.
        applyParkingUpdateToVehicle(
                session, vehicle, version, parkingStatus, seatIds, seatNos, videoTimeSec, parkingConfidence, true);
    }

    private void applyParkingUpdateToVehicle(
            AnalysisSession session,
            VehicleSlot vehicle,
            int version,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            Double videoTimeSec,
            ConfidenceSnapshot parkingConfidence,
            boolean triggerPersist) {
        if (version <= vehicle.latestVersion) {
            return;
        }
        vehicle.confidence = mergeParkingConfidence(vehicle.confidence, parkingConfidence);

        try {
            ValidatedSeatSelection validated = WookPersistenceV2Service.validateParkingSeats(
                    parkingStatus, seatIds, seatNos, session.zoneSeatsById, session.activeSeatIds);
            vehicle.latestVersion = version;
            vehicle.parkingStatus = parkingStatus;
            vehicle.hasParkingEvent = true;
            vehicle.seatIds = validated.seatIds();
            vehicle.seatNos = validated.seatNos();
            vehicle.seatValidationError = null;
            if (videoTimeSec != null) {
                vehicle.lastVideoTimeSec = videoTimeSec;
            }
        } catch (IllegalArgumentException mismatch) {
            vehicle.latestVersion = version;
            vehicle.parkingStatus = parkingStatus;
            vehicle.hasParkingEvent = true;
            vehicle.seatIds = List.of();
            vehicle.seatNos = List.of();
            vehicle.seatValidationError = mismatch.getMessage();
            if (videoTimeSec != null) {
                vehicle.lastVideoTimeSec = videoTimeSec;
            }
            String reason = "SEAT_MISMATCH: " + mismatch.getMessage();
            recordSpringError(session, "parking", "SEAT_MISMATCH", mismatch.getMessage(), false);
            recordSeatMismatchFailure(session, vehicle, reason, videoTimeSec);
            return;
        }

        if (!triggerPersist) {
            return;
        }

        if ("MATCHED".equals(vehicle.matchStatus)) {
            persistOrSkipMatchedVehicle(session, vehicle, videoTimeSec);
        } else if ("OCR_ERROR".equals(vehicle.matchStatus)) {
            persistOrSkipLogOnly(session, vehicle,
                    "OCR_ERROR_AUTO: 번호판 판독 불가로 분석 로그만 자동 저장했습니다.", null, videoTimeSec);
        }
    }

    private void pairPlateAndVehicle(
            AnalysisSession session, PlateQueueItem plateItem, VehicleSlot vehicle, Double videoTimeSec) {
        if (vehicle.matchConfirmed) {
            return;
        }
        int matchOrder = session.matchOrderSeq.incrementAndGet();
        plateItem.matched = true;
        plateItem.matchedAnalysisVehicleId = vehicle.analysisVehicleId;

        vehicle.matchConfirmed = true;
        vehicle.matchOrder = matchOrder;
        vehicle.plate = plateItem.plate;
        vehicle.ocrStatus = plateItem.ocrStatus;
        vehicle.matchStatus = "OK".equals(plateItem.ocrStatus) ? "MATCHED" : "OCR_ERROR";
        vehicle.confidence = mergeMatchedConfidence(vehicle.confidence, plateItem.confidence);
        session.matchedCount++;

        if (session.firstMatchNanos == null && session.sessionStartNanos != null) {
            session.firstMatchNanos = System.nanoTime();
        }

        emitMatchResult(session, vehicle.entryOrder, vehicle.analysisVehicleId, vehicle.initialTrackId,
                vehicle.plate, vehicle.ocrStatus, vehicle.matchStatus, videoTimeSec, vehicle.confidence);

        if (vehicle.seatValidationError != null) {
            recordSeatMismatchFailure(session, vehicle, "SEAT_MISMATCH: " + vehicle.seatValidationError, videoTimeSec);
            return;
        }

        if ("MATCHED".equals(vehicle.matchStatus)) {
            persistOrSkipMatchedVehicle(session, vehicle, videoTimeSec);
        } else {
            persistOrSkipLogOnly(session, vehicle,
                    "OCR_ERROR_AUTO: 번호판 판독 불가로 분석 로그만 자동 저장했습니다.", null, videoTimeSec);
        }
    }

    private boolean handleLayoutReady(AnalysisSession session, JsonNode data) {
        try {
            ZoneLayout validated = WookPersistenceV2Service.validateLayoutNode(
                    session.zoneId, session.zoneSeatsById, data);
            session.currentLayout = validated;
            if (session.persist) {
                long dbStart = System.nanoTime();
                long savedRevision;
                try {
                    savedRevision = persistenceService.saveZoneLayout(
                            session.zoneId, session.layoutRevision, validated);
                } finally {
                    session.dbTotalNanos += (System.nanoTime() - dbStart);
                    session.dbWriteCount++;
                }
                session.layoutRevision = savedRevision;
                layoutCache.put(session.zoneId, new CachedZoneLayout(savedRevision, validated));
            }
            return true;
        } catch (IllegalArgumentException mismatch) {
            // 주차 소스만 실패 종료하고 번호판 소스는 계속 수신한다.
            recordSpringError(session, "layout", "LAYOUT_MISMATCH", mismatch.getMessage(), true);
            return false;
        } catch (WookV2ApiException conflict) {
            // 다른 작업(사진 배치 교체 등)이 이미 최신 배치를 저장한 경우 덮어쓰지 않고 오래된 캐시도 비운다.
            layoutCache.remove(session.zoneId);
            recordSpringError(session, "layout", conflict.getCode(), conflict.getMessage(), false);
            return true;
        } catch (RuntimeException dbFailure) {
            recordSpringError(session, "layout", "LAYOUT_SAVE_FAILED",
                    "주차면 레이아웃 저장 실패: " + conciseError(dbFailure), false);
            return true;
        }
    }

    private void persistOrSkipMatchedVehicle(AnalysisSession session, VehicleSlot vehicle, Double videoTimeSec) {
        String stateKey = vehicle.matchStatus + "|" + vehicle.parkingStatus + "|" + vehicle.latestVersion;
        if (stateKey.equals(vehicle.lastPersistedStateKey)) {
            return;
        }

        if (!session.persist) {
            vehicle.saveStatus = "SKIPPED";
            vehicle.saveReason = "persist=false";
            vehicle.lastPersistedStateKey = stateKey;
            session.skippedCount++;
            emitRecordSaved(session, vehicle.analysisVehicleId, null, null, null, "SKIPPED", "persist=false", videoTimeSec);
            return;
        }

        MatchedPersistCommand cmd = new MatchedPersistCommand(
                session.sessionId,
                session.ownerAdminId,
                session.branchId,
                session.zoneId,
                vehicle.analysisVehicleId,
                vehicle.entryOrder,
                vehicle.initialTrackId,
                vehicle.plate,
                vehicle.ocrStatus,
                vehicle.matchStatus,
                vehicle.parkingStatus,
                vehicle.hasParkingEvent,
                vehicle.seatIds,
                vehicle.seatNos,
                vehicle.recordId,
                vehicle.latestVersion,
                videoTimeSec != null ? videoTimeSec : vehicle.lastVideoTimeSec);

        long dbStart = System.nanoTime();
        try {
            PersistOutcome outcome = persistenceService.persistMatchedVehicle(cmd);
            session.dbTotalNanos += (System.nanoTime() - dbStart);
            session.dbWriteCount++;

            vehicle.analysisRecordId = outcome.analysisRecordId();
            vehicle.recordId = outcome.recordId();
            vehicle.vehicleId = outcome.vehicleId();
            if ("PARKED".equals(vehicle.parkingStatus) && vehicle.seatIds.size() == 1) {
                vehicle.savedVersion = vehicle.latestVersion;
                vehicle.savedSeatId = vehicle.seatIds.get(0);
            }
            vehicle.saveStatus = outcome.saveStatus();
            vehicle.saveReason = outcome.reason();
            vehicle.lastPersistedStateKey = stateKey;
            session.savedOrUpdatedCount++;

            emitRecordSaved(session, vehicle.analysisVehicleId, outcome.analysisRecordId(),
                    outcome.recordId(), outcome.vehicleId(), outcome.saveStatus(), outcome.reason(), videoTimeSec);
        } catch (RuntimeException failure) {
            session.dbTotalNanos += (System.nanoTime() - dbStart);
            session.dbWriteCount++;
            session.saveFailureCount++;

            String reason = "DB_SAVE_FAILED: " + conciseError(failure);
            vehicle.saveStatus = "FAILED";
            vehicle.saveReason = reason;
            emitRecordSaved(session, vehicle.analysisVehicleId, vehicle.analysisRecordId,
                    vehicle.recordId, vehicle.vehicleId, "FAILED", reason, videoTimeSec);
        }
    }

    private void persistOrSkipLogOnly(
            AnalysisSession session,
            VehicleSlot vehicle,
            String reason,
            String saveError,
            Double videoTimeSec) {
        String stateKey = vehicle.matchStatus + "|" + vehicle.parkingStatus + "|" + vehicle.latestVersion + "|LOG";
        if (stateKey.equals(vehicle.lastPersistedStateKey)) {
            return;
        }

        if (!session.persist) {
            vehicle.saveStatus = "SKIPPED";
            vehicle.saveReason = "persist=false";
            vehicle.lastPersistedStateKey = stateKey;
            session.skippedCount++;
            emitRecordSaved(session, vehicle.analysisVehicleId, null, null, null, "SKIPPED", "persist=false", videoTimeSec);
            return;
        }

        LogOnlyPersistCommand cmd = new LogOnlyPersistCommand(
                session.sessionId,
                session.ownerAdminId,
                session.branchId,
                session.zoneId,
                vehicle.analysisVehicleId,
                vehicle.entryOrder,
                vehicle.initialTrackId,
                vehicle.plate,
                vehicle.ocrStatus,
                vehicle.matchStatus,
                vehicle.parkingStatus,
                vehicle.seatIds,
                vehicle.seatNos,
                vehicle.recordId,
                vehicle.latestVersion,
                "LOG_ONLY",
                reason,
                saveError,
                videoTimeSec != null ? videoTimeSec : vehicle.lastVideoTimeSec);

        long dbStart = System.nanoTime();
        try {
            PersistOutcome outcome = persistenceService.persistAnalysisLogOnly(cmd);
            session.dbTotalNanos += (System.nanoTime() - dbStart);
            session.dbWriteCount++;

            vehicle.analysisRecordId = outcome.analysisRecordId();
            if ("PARKED".equals(vehicle.parkingStatus) && vehicle.seatIds.size() == 1) {
                vehicle.savedVersion = vehicle.latestVersion;
                vehicle.savedSeatId = vehicle.seatIds.get(0);
            }
            vehicle.saveStatus = "LOG_ONLY";
            vehicle.saveReason = reason;
            vehicle.lastPersistedStateKey = stateKey;
            session.logOnlyCount++;

            emitRecordSaved(session, vehicle.analysisVehicleId, outcome.analysisRecordId(),
                    null, null, "LOG_ONLY", reason, videoTimeSec);
        } catch (RuntimeException failure) {
            session.dbTotalNanos += (System.nanoTime() - dbStart);
            session.dbWriteCount++;
            session.saveFailureCount++;

            String failReason = "DB_LOG_SAVE_FAILED: " + conciseError(failure);
            vehicle.saveStatus = "FAILED";
            vehicle.saveReason = failReason;
            emitRecordSaved(session, vehicle.analysisVehicleId, vehicle.analysisRecordId,
                    null, null, "FAILED", failReason, videoTimeSec);
        }
    }

    private void recordSeatMismatchFailure(
            AnalysisSession session, VehicleSlot vehicle, String reason, Double videoTimeSec) {
        session.saveFailureCount++;
        vehicle.saveStatus = "FAILED";
        vehicle.saveReason = reason;

        Long analysisRecordId = vehicle.analysisRecordId;
        if (session.persist) {
            LogOnlyPersistCommand cmd = new LogOnlyPersistCommand(
                    session.sessionId,
                    session.ownerAdminId,
                    session.branchId,
                    session.zoneId,
                    vehicle.analysisVehicleId,
                    vehicle.entryOrder,
                    vehicle.initialTrackId,
                    vehicle.plate,
                    vehicle.ocrStatus,
                    vehicle.matchStatus,
                    vehicle.parkingStatus,
                    vehicle.seatIds,
                    vehicle.seatNos,
                    vehicle.recordId,
                    vehicle.latestVersion,
                    "FAILED",
                    reason,
                    reason,
                    videoTimeSec != null ? videoTimeSec : vehicle.lastVideoTimeSec);
            long dbStart = System.nanoTime();
            try {
                PersistOutcome outcome = persistenceService.persistAnalysisLogOnly(cmd);
                analysisRecordId = outcome.analysisRecordId();
                vehicle.analysisRecordId = analysisRecordId;
            } catch (RuntimeException ignored) {
                // 실패 로그 저장이 실패해도 원래의 SEAT_MISMATCH 실패 이벤트를 반드시 전달한다.
            } finally {
                session.dbTotalNanos += (System.nanoTime() - dbStart);
                session.dbWriteCount++;
            }
        }

        emitRecordSaved(session, vehicle.analysisVehicleId, analysisRecordId,
                vehicle.recordId, vehicle.vehicleId, "FAILED", reason, videoTimeSec);
    }

    private void finalizeSession(AnalysisSession session) {
        synchronized (session.stateLock) {
            // 취소된 세션이나 이미 종료된 세션은 정상 완료 콜백으로 뒤집지 않는다.
            if (session.canceled.get() || session.finished) {
                return;
            }

            // 두 소스가 모두 종료된 뒤 큐에 남은 항목을 UNMATCHED로 확정한다.
            while (!session.plateQueue.isEmpty()) {
                PlateQueueItem plate = session.plateQueue.pollFirst();
                emitMatchResult(session, plate.entryOrder, null, null, plate.plate, plate.ocrStatus,
                        "UNMATCHED", plate.videoTimeSec, plate.confidence);
            }
            while (!session.vehicleQueue.isEmpty()) {
                VehicleSlot vehicle = session.vehicleQueue.pollFirst();
                if (!vehicle.matchConfirmed) {
                    vehicle.matchStatus = "UNMATCHED";
                    emitMatchResult(session, vehicle.entryOrder, vehicle.analysisVehicleId, vehicle.initialTrackId,
                            null, null, "UNMATCHED", vehicle.lastVideoTimeSec, vehicle.confidence);
                    persistOrSkipLogOnly(session, vehicle,
                            "UNMATCHED: 대응 번호판 결과가 없어 분석 로그만 저장했습니다.", null, vehicle.lastVideoTimeSec);
                }
            }

            long mergeDoneNanos = System.nanoTime();
            if (session.sessionStartNanos != null) {
                session.analysisElapsedMs = nanosToMs(mergeDoneNanos - session.sessionStartNanos);
            }

            Map<String, Object> analysisCompleteData = new LinkedHashMap<>();
            analysisCompleteData.put("execution", session.execution);
            analysisCompleteData.put("parking_engine", session.parkingEngine);
            analysisCompleteData.put("persist", session.persist);
            analysisCompleteData.put("plate_status", session.plateStatus);
            analysisCompleteData.put("parking_status", session.parkingStatus);
            analysisCompleteData.put("plate_completed", session.plateCompleted);
            analysisCompleteData.put("parking_completed", session.parkingCompleted);
            analysisCompleteData.put("analysis_elapsed_ms", session.analysisElapsedMs);
            analysisCompleteData.put("plate_elapsed_ms", session.plateElapsedMs);
            analysisCompleteData.put("parking_elapsed_ms", session.parkingElapsedMs);
            session.emitSpringEvent("analysis_complete", null, analysisCompleteData);

            String finalStatus = determineFinalStatus(session);
            session.status = finalStatus;
            session.completedAt = LocalDateTime.now(SEOUL);
            session.completedNanos = System.nanoTime();
            if (session.sessionStartNanos != null) {
                session.totalElapsedMs = nanosToMs(session.completedNanos - session.sessionStartNanos);
            }

            MetricsSnapshot metrics = session.buildMetrics();
            Map<String, Object> completeData = new LinkedHashMap<>();
            completeData.put("status", finalStatus);
            completeData.put("plate_status", session.plateStatus);
            completeData.put("parking_status", session.parkingStatus);
            completeData.put("execution", session.execution);
            completeData.put("parking_engine", session.parkingEngine);
            completeData.put("persist", session.persist);
            completeData.put("metrics", metrics);
            session.emitSpringEvent("complete", null, completeData);
        }
    }

    private static String determineFinalStatus(AnalysisSession session) {
        if (session.errors.isEmpty()
                && session.saveFailureCount == 0
                && session.plateCompleted
                && session.parkingCompleted) {
            return "COMPLETED";
        }
        if (session.persist) {
            if (session.savedOrUpdatedCount > 0 || session.logOnlyCount > 0) {
                return "PARTIAL";
            }
            if (session.plateCompleted || session.parkingCompleted) {
                return session.saveFailureCount > 0 ? "FAILED" : "PARTIAL";
            }
            return "FAILED";
        }
        if (session.plateCompleted || session.parkingCompleted
                || session.matchedCount > 0
                || !session.plateResults.isEmpty()
                || !session.vehicleList.isEmpty()) {
            return "PARTIAL";
        }
        return "FAILED";
    }

    private void handleSourceFailure(AnalysisSession session, String source, String code, String message) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.finished) {
                return;
            }
            markSourceStatus(session, source, "FAILED");
            // 실패한 소스만 종료 처리하고 다른 소스의 HTTP 스트림은 중단하지 않는다.
            recordSpringError(session, source, code, message, true);
        }
    }

    private static void markSourceStatus(AnalysisSession session, String source, String status) {
        if ("plate".equals(source)) {
            session.plateStatus = status;
            if ("COMPLETED".equals(status)) {
                session.plateCompleted = true;
            }
        } else if ("parking".equals(source)) {
            session.parkingStatus = status;
            if ("COMPLETED".equals(status)) {
                session.parkingCompleted = true;
            }
        }
    }

    private void recordSpringError(
            AnalysisSession session, String stage, String code, String message, boolean fatal) {
        session.errors.add(new ErrorSnapshot("spring", stage, code, message, fatal));
        Map<String, Object> errorData = new LinkedHashMap<>();
        errorData.put("stage", stage);
        errorData.put("code", code);
        errorData.put("message", message);
        errorData.put("fatal", fatal);
        session.emitSpringEvent("error", null, errorData);
    }

    private void emitMatchResult(
            AnalysisSession session,
            int entryOrder,
            String analysisVehicleId,
            String initialTrackId,
            String plate,
            String ocrStatus,
            String matchStatus,
            Double videoTimeSec,
            ConfidenceSnapshot confidence) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("entry_order", entryOrder);
        data.put("analysis_vehicle_id", analysisVehicleId);
        data.put("initial_track_id", initialTrackId);
        data.put("plate", plate);
        data.put("ocr_status", ocrStatus);
        data.put("match_status", matchStatus);
        data.put("confidence", confidence);
        session.emitSpringEvent("match_result", videoTimeSec, data);
    }

    private void emitRecordSaved(
            AnalysisSession session,
            String analysisVehicleId,
            Long analysisRecordId,
            Long recordId,
            Long vehicleId,
            String saveStatus,
            String reason,
            Double videoTimeSec) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("analysis_vehicle_id", analysisVehicleId);
        data.put("analysis_record_id", analysisRecordId);
        data.put("record_id", recordId);
        data.put("vehicle_id", vehicleId);
        data.put("save_status", saveStatus);
        data.put("reason", reason);
        session.emitSpringEvent("record_saved", videoTimeSec, data);
    }

    private ZoneLayout resolveLayout(ZoneContextData zoneContext) {
        long dbRevision = zoneContext.layoutRevision();
        if (zoneContext.storedLayout() != null) {
            layoutCache.put(zoneContext.zoneId(), new CachedZoneLayout(dbRevision, zoneContext.storedLayout()));
            return zoneContext.storedLayout();
        }
        CachedZoneLayout cached = layoutCache.get(zoneContext.zoneId());
        if (cached != null
                && cached.revision() == dbRevision
                && isLayoutValidForSeats(cached.layout(), zoneContext.zoneId(), zoneContext.seatsById())) {
            return cached.layout();
        }
        layoutCache.remove(zoneContext.zoneId());
        return null;
    }

    private boolean isLayoutValidForSeats(
            ZoneLayout layout, Long zoneId, Map<Long, ContextSeat> seatsById) {
        if (!zoneId.equals(layout.zoneId()) || layout.seats().size() != seatsById.size()) {
            return false;
        }
        for (var seat : layout.seats()) {
            ContextSeat expected = seatsById.get(seat.seatId());
            if (expected == null
                    || !expected.seatNo().equals(seat.seatNo())
                    || !expected.canonicalNo().equals(seat.canonicalNo())) {
                return false;
            }
        }
        return true;
    }

    private AnalysisSession requireOwnedSession(LoginUser loginUser, String sessionId) {
        AnalysisSession session = sessions.get(sessionId);
        if (session == null) {
            persistenceService.verifyAdmin(loginUser);
            throw WookV2ApiException.sessionNotFound();
        }
        persistenceService.verifyAdminSessionOwnership(loginUser, session.ownerAdminId, session.branchId);
        return session;
    }

    private CloseableHttpClient openStreamingClient() {
        var connections = new BasicHttpClientConnectionManager();
        connections.setConnectionConfig(streamingConnectionConfig);
        return HttpClients.custom()
                .setConnectionManager(connections)
                .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false).build())
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableContentCompression()
                .build();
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

    private void releaseActiveSlotOnce(AnalysisSession session) {
        if (session.activeSlotReleased.compareAndSet(false, true)) {
            activeSessionCount.decrementAndGet();
        }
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
            } else if (node.isNumber()) {
                return node.toString();
            }
        }
        return null;
    }

    private static Path copyToTempFile(String prefix, MultipartFile file) throws IOException {
        String ext = extractExtension(file.getOriginalFilename());
        Path temp = Files.createTempFile(prefix, ext);
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            return temp;
        } catch (IOException e) {
            deleteQuietly(temp);
            throw e;
        }
    }

    private static String extractExtension(String originalFilename) {
        if (originalFilename == null) {
            return ".mp4";
        }
        int dot = originalFilename.lastIndexOf('.');
        if (dot >= 0 && dot < originalFilename.length() - 1) {
            String ext = originalFilename.substring(dot).replaceAll("[^a-zA-Z0-9.]", "");
            if (ext.length() >= 2 && ext.length() <= 10) {
                return ext;
            }
        }
        return ".mp4";
    }

    private static String safeFilename(String originalFilename, String fallback) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return fallback;
        }
        String name = Path.of(originalFilename).getFileName().toString();
        return name.isBlank() ? fallback : name;
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // 임시 파일 정리 실패는 흐름을 중단시키지 않는다.
            }
        }
    }

    private static double parseVehicleRetentionSec(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_VEHICLE_RETENTION_SEC;
        }
        String trimmed = raw.trim();
        if (!DECIMAL_PATTERN.matcher(trimmed).matches()) {
            throw new WookV2ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ANALYSIS_OPTIONS",
                    "vehicleRetentionSec는 1.2 이상 3.0 이하의 숫자여야 합니다.");
        }
        double value;
        try {
            value = Double.parseDouble(trimmed);
        } catch (NumberFormatException e) {
            throw new WookV2ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ANALYSIS_OPTIONS",
                    "vehicleRetentionSec는 1.2 이상 3.0 이하의 숫자여야 합니다.");
        }
        if (!Double.isFinite(value)
                || value < MIN_VEHICLE_RETENTION_SEC
                || value > MAX_VEHICLE_RETENTION_SEC) {
            throw new WookV2ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ANALYSIS_OPTIONS",
                    "vehicleRetentionSec는 1.2 이상 3.0 이하의 숫자여야 합니다.");
        }
        return value;
    }

    private static int parseIntOption(String raw, String fieldName, int defaultValue, int min, int max) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String trimmed = raw.trim();
        if (!INTEGER_PATTERN.matcher(trimmed).matches()) {
            throw new WookV2ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ANALYSIS_OPTIONS",
                    fieldName + "는 " + min + " 이상 " + max + " 이하의 정수여야 합니다.");
        }
        int value;
        try {
            value = Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            throw new WookV2ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ANALYSIS_OPTIONS",
                    fieldName + "는 " + min + " 이상 " + max + " 이하의 정수여야 합니다.");
        }
        if (value < min || value > max) {
            throw new WookV2ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ANALYSIS_OPTIONS",
                    fieldName + "는 " + min + " 이상 " + max + " 이하의 정수여야 합니다.");
        }
        return value;
    }

    private static String normalizeChoice(String value, Set<String> allowed, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldName + " 값이 필요합니다.");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, fieldName + " 값이 올바르지 않습니다: " + value);
        }
        return normalized;
    }

    private static boolean isNdjson(String header) {
        if (header == null) {
            return false;
        }
        try {
            MediaType contentType = MediaType.parseMediaType(header);
            return MediaType.APPLICATION_NDJSON.equalsTypeAndSubtype(contentType)
                    && (contentType.getCharset() == null || UTF_8.equals(contentType.getCharset()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String readLineUtf8(InputStream input) throws IOException {
        var line = new ByteArrayOutputStream();
        int b;
        boolean sawAny = false;
        while ((b = input.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                line.write(b);
            }
        }
        if (!sawAny && line.size() == 0) {
            return null;
        }
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(line.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Python NDJSON UTF-8 디코딩 오류", e);
        }
    }

    private static String readShortBody(InputStream body) {
        try {
            byte[] buf = body.readNBytes(512);
            return new String(buf, UTF_8).replaceAll("\\s+", " ").trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static List<Long> readLongArray(JsonNode node) {
        if (!node.isArray()) {
            return List.of();
        }
        List<Long> result = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            if (item.isIntegralNumber()) {
                result.add(item.asLong());
            } else {
                result.add(null);
            }
        }
        return result;
    }

    private static List<String> readStringArray(JsonNode node) {
        if (!node.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            result.add(item.isString() ? item.asString() : null);
        }
        return result;
    }

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private static String conciseError(Throwable t) {
        Throwable root = NestedExceptionUtils.getMostSpecificCause(t);
        String msg = root.getMessage();
        if (msg == null || msg.isBlank()) {
            return root.getClass().getSimpleName();
        }
        return msg.length() > 200 ? msg.substring(0, 200) : msg;
    }

    private static double nanosToMs(long nanos) {
        return Math.round((nanos / 1_000_000.0) * 100.0) / 100.0;
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    private enum StreamAction {
        CONTINUE, COMPLETED, FAILED, CANCELED
    }

    private record AdminBranchKey(Long adminId, Long branchId) {
    }

    private record CachedZoneLayout(long revision, ZoneLayout layout) {
    }

    private static final class PlateQueueItem {
        final String detectionId;
        final int entryOrder;
        final String plate;
        final String ocrStatus;
        final Double videoTimeSec;
        final ConfidenceSnapshot confidence;
        boolean matched;
        String matchedAnalysisVehicleId;

        PlateQueueItem(
                String detectionId,
                int entryOrder,
                String plate,
                String ocrStatus,
                Double videoTimeSec,
                ConfidenceSnapshot confidence) {
            this.detectionId = detectionId;
            this.entryOrder = entryOrder;
            this.plate = plate;
            this.ocrStatus = ocrStatus;
            this.videoTimeSec = videoTimeSec;
            this.confidence = confidence;
        }

        PlateSlotSnapshot toSnapshot() {
            return new PlateSlotSnapshot(
                    detectionId, entryOrder, plate, ocrStatus, matched, matchedAnalysisVehicleId, videoTimeSec, confidence);
        }
    }

    private record PendingParkingEvent(
            int version,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            Double videoTimeSec,
            ConfidenceSnapshot confidence) {
    }

    private static final class VehicleSlot {
        final String sessionId;
        final int entryOrder;
        final String analysisVehicleId;
        final String initialTrackId;
        boolean matchConfirmed;
        Integer matchOrder;
        String plate;
        String ocrStatus;
        String matchStatus = "PENDING";
        String parkingStatus;
        boolean hasParkingEvent;
        List<Long> seatIds = List.of();
        List<String> seatNos = List.of();
        int latestVersion = 0;
        Integer savedVersion;
        Long savedSeatId;
        Long analysisRecordId;
        Long recordId;
        Long vehicleId;
        String saveStatus;
        String saveReason;
        String seatValidationError;
        String lastPersistedStateKey;
        Double lastVideoTimeSec;
        ConfidenceSnapshot confidence;

        VehicleSlot(
                String sessionId,
                int entryOrder,
                String analysisVehicleId,
                String initialTrackId,
                Double videoTimeSec,
                ConfidenceSnapshot confidence) {
            this.sessionId = sessionId;
            this.entryOrder = entryOrder;
            this.analysisVehicleId = analysisVehicleId;
            this.initialTrackId = initialTrackId;
            this.lastVideoTimeSec = videoTimeSec;
            this.confidence = confidence;
        }

        VehicleSlotSnapshot toSnapshot() {
            return new VehicleSlotSnapshot(
                    sessionId,
                    entryOrder,
                    matchOrder,
                    analysisVehicleId,
                    initialTrackId,
                    plate,
                    ocrStatus,
                    matchStatus,
                    parkingStatus,
                    seatIds,
                    seatNos,
                    latestVersion,
                    latestVersion,
                    savedVersion,
                    analysisRecordId,
                    recordId,
                    vehicleId,
                    saveStatus,
                    saveReason,
                    lastVideoTimeSec,
                    confidence);
        }
    }

    private static final class AnalysisSession {
        final String sessionId;
        final String serverInstanceId;
        final Long ownerAdminId;
        final Long branchId;
        final Long zoneId;
        final List<ContextSeat> zoneSeats;
        final Map<Long, ContextSeat> zoneSeatsById;
        final Set<Long> activeSeatIds;
        final String parkingEngine;
        final String execution;
        final boolean persist;
        final SessionAnalysisOptions analysisOptions;
        final PlatePythonAnalysisOptions platePythonOptions;
        final ParkingPythonAnalysisOptions parkingPythonOptions;
        final ZoneLayout initialLayout;
        final Path plateTempFile;
        final String plateFilename;
        final MediaType plateMediaType;
        final Path parkingTempFile;
        final String parkingFilename;
        final MediaType parkingMediaType;
        final int maxEvents;
        final LocalDateTime startedAt = LocalDateTime.now(SEOUL);

        final Object stateLock = new Object();
        final Object manualSaveLock = new Object();
        final Object eventLogLock = new Object();
        final List<EventEnvelope> eventLog = new ArrayList<>();
        final AtomicLong springSeq = new AtomicLong(0);
        final AtomicInteger matchOrderSeq = new AtomicInteger(0);
        final AtomicBoolean canceled = new AtomicBoolean(false);
        final AtomicBoolean activeSlotReleased = new AtomicBoolean(false);
        final CopyOnWriteArrayList<HttpPost> activeRequests = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<CloseableHttpClient> activeClients = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<CloseableHttpResponse> activeResponses = new CopyOnWriteArrayList<>();

        final Set<Long> seenPlateSeqs = new HashSet<>();
        final Set<Long> seenParkingSeqs = new HashSet<>();
        final Set<String> seenPlateDetectionKeys = new HashSet<>();

        // 실제 FIFO 매칭 큐와 전체 결과 목록
        final Deque<PlateQueueItem> plateQueue = new ArrayDeque<>();
        final Deque<VehicleSlot> vehicleQueue = new ArrayDeque<>();
        final List<PlateQueueItem> plateResults = new ArrayList<>();
        final List<VehicleSlot> vehicleList = new ArrayList<>();
        final Map<String, VehicleSlot> vehicleSlotsById = new LinkedHashMap<>();
        final Map<String, PendingParkingEvent> pendingParkingByVehicleId = new LinkedHashMap<>();
        final List<ErrorSnapshot> errors = new ArrayList<>();
        final Map<String, JsonNode> pythonMetrics = new LinkedHashMap<>();

        volatile Future<?> coordinatorFuture;
        volatile CompletableFuture<Void> plateFuture;
        volatile CompletableFuture<Void> parkingFuture;

        volatile String status = "ACCEPTED";
        volatile String plateStatus = "WAITING";
        volatile String parkingStatus = "WAITING";
        volatile boolean finished = false;
        volatile boolean retired = false;
        volatile long lastEventSeq = 0;
        volatile long completedNanos = 0;

        ZoneLayout currentLayout;
        long layoutRevision;
        LocalDateTime completedAt;
        boolean plateCompleted;
        boolean parkingCompleted;
        int matchedCount;
        int savedOrUpdatedCount;
        int logOnlyCount;
        int skippedCount;
        int saveFailureCount;

        Long sessionStartNanos;
        Long firstEventNanos;
        Long firstMatchNanos;
        Long firstParkingNanos;
        Double plateElapsedMs;
        Double parkingElapsedMs;
        Double analysisElapsedMs;
        long dbTotalNanos;
        int dbWriteCount;
        Double totalElapsedMs;

        AnalysisSession(
                String sessionId,
                String serverInstanceId,
                ZoneContextData zoneContext,
                String parkingEngine,
                String execution,
                boolean persist,
                SessionAnalysisOptions analysisOptions,
                PlatePythonAnalysisOptions platePythonOptions,
                ParkingPythonAnalysisOptions parkingPythonOptions,
                ZoneLayout initialLayout,
                Path plateTempFile,
                String plateFilename,
                MediaType plateMediaType,
                Path parkingTempFile,
                String parkingFilename,
                MediaType parkingMediaType,
                int maxEvents) {
            this.sessionId = sessionId;
            this.serverInstanceId = serverInstanceId;
            this.ownerAdminId = zoneContext.adminId();
            this.branchId = zoneContext.branchId();
            this.zoneId = zoneContext.zoneId();
            this.zoneSeats = zoneContext.seats();
            this.zoneSeatsById = zoneContext.seatsById();
            this.activeSeatIds = zoneContext.activeSeatIds();
            this.parkingEngine = parkingEngine;
            this.execution = execution;
            this.persist = persist;
            this.analysisOptions = analysisOptions;
            this.platePythonOptions = platePythonOptions;
            this.parkingPythonOptions = parkingPythonOptions;
            this.initialLayout = initialLayout;
            this.currentLayout = initialLayout;
            this.layoutRevision = zoneContext.layoutRevision();
            this.plateTempFile = plateTempFile;
            this.plateFilename = plateFilename;
            this.plateMediaType = plateMediaType;
            this.parkingTempFile = parkingTempFile;
            this.parkingFilename = parkingFilename;
            this.parkingMediaType = parkingMediaType;
            this.maxEvents = maxEvents;
        }

        void emitForwardedEvent(String source, long seq, String type, Double videoTimeSec, Object data) {
            appendEvent(source, seq, type, videoTimeSec, data, false);
        }

        void emitSpringEvent(String type, Double videoTimeSec, Object data) {
            long seq = springSeq.incrementAndGet();
            appendEvent("spring", seq, type, videoTimeSec, data, "complete".equals(type));
        }

        private void appendEvent(
                String source, long seq, String type, Double videoTimeSec, Object data, boolean terminal) {
            synchronized (eventLogLock) {
                long eventSeq = ++lastEventSeq;
                eventLog.add(new EventEnvelope(sessionId, eventSeq, source, seq, type, videoTimeSec, data));
                if (eventLog.size() > maxEvents) {
                    eventLog.remove(0);
                }
                if (terminal) {
                    finished = true;
                }
                eventLogLock.notifyAll();
            }
        }

        boolean isFinished() {
            return finished;
        }

        void wakeSubscribers() {
            synchronized (eventLogLock) {
                eventLogLock.notifyAll();
            }
        }

        void ensureFinished() {
            synchronized (eventLogLock) {
                if (!finished) {
                    finished = true;
                    completedNanos = System.nanoTime();
                }
                eventLogLock.notifyAll();
            }
        }

        void retireAfterReplacement() {
            synchronized (eventLogLock) {
                retired = true;
                eventLog.clear();
                eventLogLock.notifyAll();
            }
            cleanupTempFiles();
        }

        void registerRequest(HttpPost request) {
            activeRequests.add(request);
        }

        void unregisterRequest(HttpPost request) {
            activeRequests.remove(request);
        }

        void registerClient(CloseableHttpClient client) {
            activeClients.add(client);
        }

        void unregisterClient(CloseableHttpClient client) {
            activeClients.remove(client);
        }

        void registerResponse(CloseableHttpResponse response) {
            activeResponses.add(response);
        }

        void unregisterResponse(CloseableHttpResponse response) {
            activeResponses.remove(response);
        }

        void abortBothUpstreams() {
            for (HttpPost req : activeRequests) {
                req.cancel();
            }
            for (CloseableHttpResponse response : activeResponses) {
                response.close(CloseMode.IMMEDIATE);
            }
            for (CloseableHttpClient client : activeClients) {
                client.close(CloseMode.IMMEDIATE);
            }
        }

        void cancelFutures() {
            CompletableFuture<Void> pf = plateFuture;
            if (pf != null) {
                pf.cancel(true);
            }
            CompletableFuture<Void> pkf = parkingFuture;
            if (pkf != null) {
                pkf.cancel(true);
            }
            Future<?> cf = coordinatorFuture;
            if (cf != null) {
                cf.cancel(true);
            }
        }

        void cleanupTempFiles() {
            deleteQuietly(plateTempFile);
            deleteQuietly(parkingTempFile);
        }

        MetricsSnapshot buildMetrics() {
            Double firstEventMs = (sessionStartNanos != null && firstEventNanos != null)
                    ? nanosToMs(firstEventNanos - sessionStartNanos) : null;
            Double firstMatchMs = (sessionStartNanos != null && firstMatchNanos != null)
                    ? nanosToMs(firstMatchNanos - sessionStartNanos) : null;
            Double firstParkingMs = (sessionStartNanos != null && firstParkingNanos != null)
                    ? nanosToMs(firstParkingNanos - sessionStartNanos) : null;
            Double dbTotalMs = dbWriteCount > 0
                    ? Double.valueOf(nanosToMs(dbTotalNanos))
                    : (persist ? Double.valueOf(0.0) : null);

            Map<String, JsonNode> pyMetrics = new LinkedHashMap<>();
            pyMetrics.put("plate", pythonMetrics.get("plate"));
            pyMetrics.put("parking", pythonMetrics.get("parking"));

            return new MetricsSnapshot(
                    execution,
                    parkingEngine,
                    persist,
                    firstEventMs,
                    firstMatchMs,
                    firstParkingMs,
                    plateElapsedMs,
                    parkingElapsedMs,
                    analysisElapsedMs,
                    dbTotalMs,
                    dbWriteCount,
                    totalElapsedMs,
                    pyMetrics);
        }

        SessionStatusResponse toStatusResponse() {
            long seqSnapshot;
            synchronized (eventLogLock) {
                seqSnapshot = lastEventSeq;
            }
            List<PlateSlotSnapshot> plates = plateResults.stream()
                    .map(PlateQueueItem::toSnapshot)
                    .toList();
            List<VehicleSlotSnapshot> vehicles = vehicleList.stream()
                    .map(VehicleSlot::toSnapshot)
                    .toList();
            return new SessionStatusResponse(
                    sessionId,
                    serverInstanceId,
                    status,
                    branchId,
                    zoneId,
                    parkingEngine,
                    execution,
                    persist,
                    initialLayout != null,
                    currentLayout,
                    plateStatus,
                    parkingStatus,
                    plateCompleted,
                    parkingCompleted,
                    plateQueue.size(),
                    vehicleQueue.size(),
                    seqSnapshot,
                    startedAt,
                    completedAt,
                    plates,
                    vehicles,
                    List.copyOf(errors),
                    buildMetrics(),
                    analysisOptions);
        }
    }
}
