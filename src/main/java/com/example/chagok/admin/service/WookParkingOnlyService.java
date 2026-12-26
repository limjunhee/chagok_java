package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.DefaultUriBuilderFactory;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.AnalysisLogItem;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.AnalysisResultItem;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.ErrorInfo;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.ParkingOnlyAnalysisOptions;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.PythonParkingOnlyOptions;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SeatListResponse;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.ParkingContext;
import com.example.chagok.admin.service.WookParkingOnlyPersistenceService.AuthorizedAdminBranch;
import com.example.chagok.admin.service.WookParkingOnlyPersistenceService.RawAnalysisResult;
import com.example.chagok.admin.service.WookParkingOnlyPersistenceService.ResolvedAnalysisRow;
import com.example.chagok.admin.service.WookParkingOnlyPersistenceService.ZoneAnalysisContext;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class WookParkingOnlyService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration FINISHED_SESSION_TTL = Duration.ofHours(2);
    private static final int MAX_FINISHED_SESSIONS = 100;
    private static final int MAX_ANALYSIS_LOGS = 500;
    private static final double DEFAULT_VEHICLE_RETENTION_SEC = 1.2;
    private static final double MIN_VEHICLE_RETENTION_SEC = 1.2;
    private static final double MAX_VEHICLE_RETENTION_SEC = 3.0;
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^[+-]?(\\d+(\\.\\d+)?|\\.\\d+)$");
    private static final Set<String> VALID_ENGINES = Set.of("geometry", "slot");
    private static final Set<String> VALID_STAGES = Set.of("RECEIVED", "ANALYZING", "COMPLETED", "FAILED");

    private final WookParkingOnlyPersistenceService persistenceService;
    private final DefaultUriBuilderFactory uriFactory;
    private final ConnectionConfig connectionConfig;
    private final ObjectReader jsonReader;
    private final JsonMapper jsonMapper;
    private final double baseTrackIntervalSec;
    private final double baseOcrIntervalSec;
    private final double baseParkingCheckIntervalSec;
    private final double baseStopConfirmSec;
    private final ExecutorService executor;

    private final ConcurrentHashMap<String, ParkingOnlySession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<AdminBranchKey, ParkingOnlySession> latestByOwner = new ConcurrentHashMap<>();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookParkingOnlyService(
            WookParkingOnlyPersistenceService persistenceService,
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.wook-parking-only.read-timeout:${app.wook-v2.read-timeout:${app.vehicle-match-api.read-timeout:PT45M}}}") String readTimeout,
            @Value("${app.wook-v2.options.track-interval-sec:0.2}") double trackIntervalSec,
            @Value("${app.wook-v2.options.ocr-interval-sec:0.2}") double ocrIntervalSec,
            @Value("${app.wook-v2.options.parking-check-interval-sec:0.5}") double parkingCheckIntervalSec,
            @Value("${app.wook-v2.options.stop-confirm-sec:2.0}") double stopConfirmSec,
            @Value("${app.wook-parking-only.max-concurrent-sessions:4}") int maxConcurrentSessions,
            JsonMapper jsonMapper) {
        this.persistenceService = persistenceService;
        this.uriFactory = new DefaultUriBuilderFactory(baseUrl);
        this.connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                .setSocketTimeout(Timeout.of(Duration.parse(readTimeout)))
                .build();
        this.jsonMapper = jsonMapper;
        this.jsonReader = jsonMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.baseTrackIntervalSec = trackIntervalSec;
        this.baseOcrIntervalSec = ocrIntervalSec;
        this.baseParkingCheckIntervalSec = parkingCheckIntervalSec;
        this.baseStopConfirmSec = stopConfirmSec;
        int poolSize = Math.max(1, maxConcurrentSessions);
        AtomicInteger threadSeq = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(poolSize, runnable -> {
            Thread thread = new Thread(runnable, "wook-parking-only-" + threadSeq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    public List<FloorDto> getFloors(LoginUser loginUser, Long branchId) {
        return persistenceService.getFloors(loginUser, branchId);
    }

    public List<ZoneDto> getZones(LoginUser loginUser, Long branchId, Long floorId) {
        return persistenceService.getZones(loginUser, branchId, floorId);
    }

    public SeatListResponse getSeats(LoginUser loginUser, Long branchId, Long floorId, Long zoneId) {
        return persistenceService.getSeats(loginUser, branchId, floorId, zoneId);
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            Long branchId,
            Long floorId,
            Long zoneId,
            String parkingEngine,
            MultipartFile parkingVideo) {
        return createSession(loginUser, branchId, floorId, zoneId, parkingEngine, parkingVideo, null);
    }

    public SessionAcceptedResponse createSession(
            LoginUser loginUser,
            Long branchId,
            Long floorId,
            Long zoneId,
            String parkingEngine,
            MultipartFile parkingVideo,
            String vehicleRetentionSecRaw) {
        if (shuttingDown.get()) {
            throw new WookParkingOnlyApiException(
                    HttpStatus.SERVICE_UNAVAILABLE, "SERVER_SHUTTING_DOWN", "서버가 종료 중입니다.");
        }
        if (parkingVideo == null || parkingVideo.isEmpty()) {
            throw WookParkingOnlyApiException.badRequest("INVALID_VIDEO", "주차 영상 파일이 필요합니다.");
        }
        String normalizedEngine = normalizeParkingEngine(parkingEngine);
        double retentionSec = parseVehicleRetentionSec(vehicleRetentionSecRaw);
        ParkingOnlyAnalysisOptions sessionOptions = new ParkingOnlyAnalysisOptions(retentionSec);
        PythonParkingOnlyOptions pythonOptions = new PythonParkingOnlyOptions(
                baseTrackIntervalSec,
                baseOcrIntervalSec,
                baseParkingCheckIntervalSec,
                baseStopConfirmSec,
                baseStopConfirmSec,
                retentionSec,
                retentionSec);
        ZoneAnalysisContext context = persistenceService.loadZoneAnalysisContext(
                loginUser, branchId, floorId, zoneId);

        cleanupExpiredSessions();

        Path tempFile = null;
        String sessionId = UUID.randomUUID().toString();
        AdminBranchKey ownerKey = new AdminBranchKey(context.adminId(), context.branchId());
        ParkingOnlySession session = null;
        ParkingOnlySession previousLatest = null;
        boolean submitted = false;
        try {
            tempFile = copyToTempFile(parkingVideo);
            String filename = safeFilename(parkingVideo.getOriginalFilename(), "parking.mp4");
            MediaType mediaType = MediaTypeFactory.getMediaType(filename)
                    .orElse(MediaType.APPLICATION_OCTET_STREAM);

            session = new ParkingOnlySession(
                    sessionId,
                    context,
                    normalizedEngine,
                    sessionOptions,
                    pythonOptions,
                    tempFile,
                    filename,
                    mediaType);
            synchronized (session.stateLock) {
                session.appendLog("accepted", "RECEIVED", "주차 분석 요청을 접수했습니다.", null, null);
            }
            sessions.put(sessionId, session);
            previousLatest = latestByOwner.put(ownerKey, session);
            ParkingOnlySession taskSession = session;
            executor.submit(() -> runAnalysis(taskSession));
            submitted = true;
            return new SessionAcceptedResponse(sessionId, "RUNNING", sessionOptions);
        } catch (IOException e) {
            throw new WookParkingOnlyApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "TEMP_FILE_ERROR", "업로드 영상을 임시 저장하지 못했습니다.");
        } finally {
            if (!submitted) {
                sessions.remove(sessionId);
                if (session != null) {
                    if (previousLatest != null) {
                        latestByOwner.replace(ownerKey, session, previousLatest);
                    } else {
                        latestByOwner.remove(ownerKey, session);
                    }
                }
                deleteQuietly(tempFile);
            }
        }
    }

    public Optional<SessionStatusResponse> getLatestSession(LoginUser loginUser, Long branchId) {
        AuthorizedAdminBranch auth = persistenceService.resolveAuthorizedAdminBranch(loginUser, branchId);
        ParkingOnlySession session = latestByOwner.get(new AdminBranchKey(auth.adminId(), auth.branchId()));
        if (session == null) {
            return Optional.empty();
        }
        return Optional.of(buildSessionStatusResponse(session));
    }

    public SessionStatusResponse getSession(LoginUser loginUser, String sessionId) {
        ParkingOnlySession session = requireOwnedSession(loginUser, sessionId);
        return buildSessionStatusResponse(session);
    }

    private SessionStatusResponse buildSessionStatusResponse(ParkingOnlySession session) {
        String status;
        String stage;
        String message;
        Integer progress;
        ErrorInfo error;
        List<AnalysisLogItem> snapshotLogs;
        List<SessionResultRow> snapshotRows;
        boolean needOccupancyRefresh = false;

        synchronized (session.stateLock) {
            status = session.status;
            stage = session.stage;
            message = session.message;
            progress = session.progress;
            error = session.error;
            snapshotLogs = List.copyOf(session.analysisLogs);
            if ("COMPLETED".equals(status)) {
                snapshotRows = new ArrayList<>(session.results.size());
                for (SessionResultRow row : session.results) {
                    snapshotRows.add(row.copy());
                    if (row.record == null && row.permanentBlockReason == null && row.seatId != null) {
                        needOccupancyRefresh = true;
                    }
                }
            } else {
                snapshotRows = List.of();
            }
        }

        Set<Long> occupiedSeatIds = needOccupancyRefresh
                ? persistenceService.findOccupiedSeatIds(session.zoneId)
                : Set.of();

        List<AnalysisResultItem> resultItems = new ArrayList<>(snapshotRows.size());
        for (SessionResultRow row : snapshotRows) {
            boolean saveBlocked;
            String saveBlockReason;
            if (row.record != null) {
                saveBlocked = false;
                saveBlockReason = null;
            } else if (row.permanentBlockReason != null) {
                saveBlocked = true;
                saveBlockReason = row.permanentBlockReason;
            } else if (row.seatId != null && occupiedSeatIds.contains(row.seatId)) {
                saveBlocked = true;
                saveBlockReason = "이미 점유 중인 주차면입니다.";
            } else {
                saveBlocked = false;
                saveBlockReason = null;
            }

            resultItems.add(new AnalysisResultItem(
                    row.analysisVehicleId,
                    row.seatId,
                    row.seatNo,
                    row.parkingStatus,
                    saveBlocked,
                    saveBlockReason,
                    row.record,
                    row.videoTimeSec));
        }

        return new SessionStatusResponse(
                session.sessionId,
                session.branchId,
                session.floorId,
                session.zoneId,
                session.parkingEngine,
                status,
                stage,
                message,
                progress,
                session.analysisOptions,
                snapshotLogs,
                resultItems,
                error);
    }

    public ParkingRecordDto saveResult(
            LoginUser loginUser,
            String sessionId,
            String analysisVehicleId,
            ParkingRecordDto request) {
        ParkingOnlySession session = requireOwnedSession(loginUser, sessionId);

        synchronized (session.saveLock) {
            Long seatId;
            synchronized (session.stateLock) {
                if (!"COMPLETED".equals(session.status)) {
                    throw WookParkingOnlyApiException.badRequest(
                            "SESSION_NOT_COMPLETED", "완료된 분석 세션에서만 저장할 수 있습니다.");
                }
                SessionResultRow row = session.resultsByVehicleId.get(analysisVehicleId);
                if (row == null) {
                    throw WookParkingOnlyApiException.notFound(
                            "RESULT_NOT_FOUND", "분석 결과 행을 찾을 수 없습니다.");
                }
                if (row.record != null) {
                    return row.record;
                }
                if (!"PARKED".equals(row.parkingStatus) || row.seatId == null || row.permanentBlockReason != null) {
                    throw WookParkingOnlyApiException.badRequest(
                            "INVALID_ANALYSIS_RESULT",
                            row.permanentBlockReason != null
                                    ? row.permanentBlockReason
                                    : "저장 가능한 단일 PARKED 결과가 아닙니다.");
                }
                seatId = row.seatId;
            }

            if (request == null) {
                throw WookParkingOnlyApiException.badRequest("INVALID_REQUEST", "저장 요청 본문이 필요합니다.");
            }
            String normalizedPlate = normalizePlate(request.getPlateNumber());
            LocalDateTime entryTime = request.getEntryTime();
            if (entryTime == null) {
                throw WookParkingOnlyApiException.badRequest("INVALID_ENTRY_TIME", "입차 시각(entryTime)은 필수입니다.");
            }

            ParkingRecordDto saved;
            try {
                saved = persistenceService.saveParkingRecord(
                        session.branchId,
                        session.floorId,
                        session.zoneId,
                        seatId,
                        normalizedPlate,
                        entryTime);
            } catch (DataIntegrityViolationException conflict) {
                throw persistenceService.classifySaveConflict(seatId, normalizedPlate);
            }

            synchronized (session.stateLock) {
                SessionResultRow row = session.resultsByVehicleId.get(analysisVehicleId);
                if (row != null) {
                    row.record = saved;
                }
            }
            return saved;
        }
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        for (ParkingOnlySession session : sessions.values()) {
            session.abortUpstream();
            deleteQuietly(session.tempFile);
        }
        sessions.clear();
        latestByOwner.clear();
        executor.shutdownNow();
    }

    private ParkingOnlySession requireOwnedSession(LoginUser loginUser, String sessionId) {
        Long adminId = persistenceService.requireAdminId(loginUser);
        if (sessionId == null || sessionId.isBlank()) {
            throw WookParkingOnlyApiException.notFound("SESSION_NOT_FOUND", "분석 세션을 찾을 수 없습니다.");
        }
        ParkingOnlySession session = sessions.get(sessionId);
        if (session == null) {
            throw WookParkingOnlyApiException.notFound("SESSION_NOT_FOUND", "분석 세션을 찾을 수 없습니다.");
        }
        if (!session.ownerAdminId.equals(adminId)) {
            throw WookParkingOnlyApiException.forbidden("FORBIDDEN", "본인이 생성한 분석 세션만 접근할 수 있습니다.");
        }
        return session;
    }

    private void runAnalysis(ParkingOnlySession session) {
        CloseableHttpClient client = null;
        CloseableHttpResponse response = null;
        HttpPost request = null;
        try {
            String contextJson = jsonMapper.writeValueAsString(
                    new ParkingContext(session.zoneId, session.contextSeats, session.storedLayout));
            String optionsJson = jsonMapper.writeValueAsString(session.pythonOptions);

            BasicHttpClientConnectionManager cm = new BasicHttpClientConnectionManager();
            cm.setConnectionConfig(connectionConfig);
            RequestConfig requestConfig = RequestConfig.custom()
                    .setResponseTimeout(connectionConfig.getSocketTimeout())
                    .build();
            client = HttpClients.custom()
                    .setConnectionManager(cm)
                    .setDefaultRequestConfig(requestConfig)
                    .disableAutomaticRetries()
                    .build();

            request = new HttpPost(uriFactory.builder().path("/admin/wook-parking-only/analyze").build());
            request.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_NDJSON_VALUE);
            request.setHeader(HttpHeaders.CONNECTION, "close");

            MultipartEntityBuilder multipart = MultipartEntityBuilder.create().setCharset(UTF_8);
            multipart.addPart("file", new FileBody(
                    session.tempFile.toFile(),
                    ContentType.parse(session.mediaType.toString()),
                    session.filename));
            multipart.addTextBody("session_id", session.sessionId, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            multipart.addTextBody("parking_engine", session.parkingEngine, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            multipart.addTextBody("context", contextJson, ContentType.APPLICATION_JSON.withCharset(UTF_8));
            multipart.addTextBody("options", optionsJson, ContentType.APPLICATION_JSON.withCharset(UTF_8));
            request.setEntity(multipart.build());

            session.registerUpstream(client, request, null);
            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            session.registerUpstream(client, request, response);

            int status = response.getCode();
            var contentTypeHeader = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            String contentType = contentTypeHeader == null ? null : contentTypeHeader.getValue();
            var entity = response.getEntity();
            InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();

            if (status != HttpStatus.OK.value()) {
                String snippet = readShortBody(body);
                failSession(session, "UPSTREAM_HTTP_" + status,
                        "주차 분석 서버 요청 실패 (HTTP " + status + ")" + (snippet.isBlank() ? "" : ": " + snippet));
                return;
            }
            if (!isNdjson(contentType)) {
                failSession(session, "INVALID_CONTENT_TYPE",
                        "분석 응답 형식이 application/x-ndjson이 아닙니다: " + contentType);
                return;
            }

            consumeNdjsonStream(session, body);
        } catch (IOException e) {
            if (!shuttingDown.get()) {
                Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
                boolean timeout = cause instanceof SocketTimeoutException;
                failSession(session,
                        timeout ? "UPSTREAM_TIMEOUT" : "UPSTREAM_IO_ERROR",
                        timeout
                                ? "주차 분석 서버 응답 시간이 초과됐습니다."
                                : "주차 분석 서버와 통신 중 오류가 발생했습니다: " + cause.getMessage());
            }
        } catch (Exception e) {
            if (!shuttingDown.get()) {
                log.error("주차하기 전용 분석 처리 오류: sessionId={}", session.sessionId, e);
                failSession(session, "ANALYSIS_INTERNAL_ERROR",
                        e.getMessage() == null ? "주차 분석 처리 중 오류가 발생했습니다." : e.getMessage());
            }
        } finally {
            session.clearUpstream();
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            if (client != null) {
                client.close(CloseMode.IMMEDIATE);
            }
            deleteQuietly(session.tempFile);
        }
    }

    private void consumeNdjsonStream(ParkingOnlySession session, InputStream body) throws IOException {
        BufferedInputStream input = new BufferedInputStream(body);
        boolean completed = false;
        boolean errored = false;

        while (!shuttingDown.get()) {
            String rawLine = readLineUtf8(input);
            if (rawLine == null) {
                break;
            }
            if (rawLine.isBlank()) {
                continue;
            }

            JsonNode event;
            try {
                event = jsonReader.readTree(rawLine);
            } catch (JacksonException e) {
                failSession(session, "INVALID_EVENT", "분석 이벤트 NDJSON 파싱 오류: " + e.getMessage());
                return;
            }
            if (event == null || !event.isObject()) {
                failSession(session, "INVALID_EVENT", "분석 이벤트가 JSON 객체가 아닙니다.");
                return;
            }
            String eventSessionId = event.path("session_id").asString("");
            if (!eventSessionId.isBlank() && !session.sessionId.equals(eventSessionId)) {
                failSession(session, "INVALID_EVENT", "분석 이벤트의 session_id가 일치하지 않습니다.");
                return;
            }
            String type = event.path("type").asString("").trim();
            JsonNode seqNode = event.path("seq");
            if (seqNode.isIntegralNumber()) {
                long eventSeq = seqNode.asLong();
                synchronized (session.stateLock) {
                    if (!session.seenEventSeqs.add(eventSeq)) {
                        continue;
                    }
                }
            }
            JsonNode data = event.path("data");
            if (data.isMissingNode() || data.isNull()) {
                data = jsonMapper.createObjectNode();
            } else if (!data.isObject()) {
                failSession(session, "INVALID_EVENT", "분석 이벤트의 data가 JSON 객체가 아닙니다.");
                return;
            }
            Double videoTimeSec = parseOptionalFiniteDouble(event.path("video_time_sec"));
            if (videoTimeSec == null) {
                videoTimeSec = parseOptionalFiniteDouble(data.path("video_time_sec"));
            }

            switch (type) {
                case "started" -> {
                    String stage = normalizeStage(data.path("stage").asString("ANALYZING"), "ANALYZING");
                    String msg = data.path("message").asString("주차 분석 시작");
                    synchronized (session.stateLock) {
                        if ("RUNNING".equals(session.status)) {
                            session.stage = stage;
                            session.message = msg;
                            session.appendLog("started", stage, msg, session.progress, videoTimeSec);
                        }
                    }
                }
                case "progress" -> {
                    String stage = normalizeStage(data.path("stage").asString("ANALYZING"), "ANALYZING");
                    String msg = data.has("message") && !data.path("message").isNull()
                            ? data.path("message").asString("")
                            : null;
                    Integer progress = parseProgress(data.path("progress"));
                    boolean hasProgressField = data.has("progress");
                    synchronized (session.stateLock) {
                        if ("RUNNING".equals(session.status)) {
                            session.stage = stage;
                            if (msg != null && !msg.isBlank()) {
                                session.message = msg;
                            }
                            if (hasProgressField) {
                                session.progress = progress;
                            }
                            String logMsg = (msg != null && !msg.isBlank()) ? msg : session.message;
                            session.appendLog("progress", stage, logMsg, session.progress, videoTimeSec);
                        }
                    }
                }
                case "log" -> {
                    String stage = normalizeStage(data.path("stage").asString(session.stage), session.stage);
                    String msg = data.path("message").asString("").trim();
                    if (!msg.isBlank()) {
                        synchronized (session.stateLock) {
                            if ("RUNNING".equals(session.status)) {
                                session.appendLog("log", stage, msg, session.progress, videoTimeSec);
                            }
                        }
                    }
                }
                case "completed" -> {
                    JsonNode resultsNode = data.path("results");
                    if (!resultsNode.isArray()) {
                        failSession(session, "INVALID_EVENT", "completed 이벤트에 results 배열이 없습니다.");
                        return;
                    }
                    List<RawAnalysisResult> rawResults = parseRawResults(resultsNode);
                    List<ResolvedAnalysisRow> resolvedRows = persistenceService.resolveAnalysisResults(
                            session.zoneId, session.zoneName, rawResults);
                    String doneMsg = data.has("message") && data.path("message").isString()
                            && !data.path("message").asString().isBlank()
                            ? data.path("message").asString()
                            : "주차 분석이 완료되었습니다.";
                    Integer finalProgress = data.has("progress") ? parseProgress(data.path("progress")) : 100;

                    synchronized (session.stateLock) {
                        session.results.clear();
                        session.resultsByVehicleId.clear();
                        for (ResolvedAnalysisRow resolved : resolvedRows) {
                            SessionResultRow row = new SessionResultRow(
                                    resolved.analysisVehicleId(),
                                    resolved.seatId(),
                                    resolved.seatNo(),
                                    resolved.parkingStatus(),
                                    resolved.permanentBlockReason(),
                                    resolved.videoTimeSec());
                            session.results.add(row);
                            session.resultsByVehicleId.put(row.analysisVehicleId, row);
                        }
                        session.status = "COMPLETED";
                        session.stage = "COMPLETED";
                        session.message = doneMsg;
                        session.progress = finalProgress;
                        session.error = null;
                        session.finishedAt = Instant.now();
                        session.appendLog("completed", "COMPLETED", doneMsg, finalProgress, videoTimeSec);
                    }
                    completed = true;
                    return;
                }
                case "error" -> {
                    String code = data.path("code").asString("ANALYSIS_ERROR");
                    if (code.isBlank()) {
                        code = "ANALYSIS_ERROR";
                    }
                    String msg = data.path("message").asString("주차 분석 중 오류가 발생했습니다.");
                    if (msg.isBlank()) {
                        msg = "주차 분석 중 오류가 발생했습니다.";
                    }
                    failSession(session, code, msg);
                    errored = true;
                    return;
                }
                default -> {
                    // 알 수 없는 이벤트는 무시한다.
                }
            }
        }

        if (!completed && !errored && !shuttingDown.get()) {
            failSession(session, "UNEXPECTED_EOF", "분석이 완료 신호(completed) 없이 종료되었습니다.");
        }
    }

    private List<RawAnalysisResult> parseRawResults(JsonNode resultsNode) {
        List<RawAnalysisResult> results = new ArrayList<>(resultsNode.size());
        for (JsonNode item : resultsNode) {
            if (!item.isObject()) {
                continue;
            }
            String vehicleId = item.path("analysis_vehicle_id").asString(null);
            String parkingStatus = item.path("parking_status").asString(null);

            List<Long> seatIds = new ArrayList<>();
            List<String> seatNos = new ArrayList<>();
            boolean invalid = false;

            JsonNode seatIdsNode = item.path("seat_ids");
            if (!seatIdsNode.isMissingNode() && !seatIdsNode.isNull()) {
                if (!seatIdsNode.isArray()) {
                    invalid = true;
                } else {
                    for (JsonNode n : seatIdsNode) {
                        if (n.isIntegralNumber()) {
                            seatIds.add(n.asLong());
                        } else {
                            invalid = true;
                        }
                    }
                }
            }

            JsonNode seatNosNode = item.path("seat_nos");
            if (!seatNosNode.isMissingNode() && !seatNosNode.isNull()) {
                if (!seatNosNode.isArray()) {
                    invalid = true;
                } else {
                    for (JsonNode n : seatNosNode) {
                        if (n.isString() && !n.asString().isBlank()) {
                            seatNos.add(n.asString().trim());
                        } else {
                            invalid = true;
                        }
                    }
                }
            }

            Double videoTimeSec = parseOptionalFiniteDouble(item.path("video_time_sec"));
            results.add(new RawAnalysisResult(
                    vehicleId, parkingStatus, List.copyOf(seatIds), List.copyOf(seatNos), invalid, videoTimeSec));
        }
        return results;
    }

    private void failSession(ParkingOnlySession session, String code, String message) {
        synchronized (session.stateLock) {
            if ("COMPLETED".equals(session.status)) {
                return;
            }
            session.status = "FAILED";
            session.stage = "FAILED";
            session.message = message;
            session.results.clear();
            session.resultsByVehicleId.clear();
            session.error = new ErrorInfo(code, message);
            session.finishedAt = Instant.now();
            session.appendLog("error", "FAILED", message, session.progress, null);
        }
    }

    private void cleanupExpiredSessions() {
        Instant cutoff = Instant.now().minus(FINISHED_SESSION_TTL);
        List<ParkingOnlySession> finished = new ArrayList<>();
        for (ParkingOnlySession session : sessions.values()) {
            Instant finishedAt = session.finishedAt;
            if (finishedAt != null) {
                AdminBranchKey ownerKey = new AdminBranchKey(session.ownerAdminId, session.branchId);
                if (latestByOwner.get(ownerKey) == session) {
                    // 현재 관리자/지점의 최근 세션은 새 분석 시작 전까지 유지한다.
                    continue;
                }
                if (finishedAt.isBefore(cutoff)) {
                    sessions.remove(session.sessionId, session);
                } else {
                    finished.add(session);
                }
            }
        }
        if (finished.size() > MAX_FINISHED_SESSIONS) {
            finished.sort(Comparator.comparing(s -> s.finishedAt));
            int toEvict = finished.size() - MAX_FINISHED_SESSIONS;
            for (int i = 0; i < toEvict; i++) {
                ParkingOnlySession old = finished.get(i);
                sessions.remove(old.sessionId, old);
            }
        }
    }

    private static double parseVehicleRetentionSec(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_VEHICLE_RETENTION_SEC;
        }
        String trimmed = raw.trim();
        if (!DECIMAL_PATTERN.matcher(trimmed).matches()) {
            throw WookParkingOnlyApiException.badRequest(
                    "INVALID_VEHICLE_RETENTION_SEC",
                    "vehicleRetentionSec는 1.2 이상 3.0 이하의 숫자여야 합니다.");
        }
        double value;
        try {
            value = Double.parseDouble(trimmed);
        } catch (NumberFormatException e) {
            throw WookParkingOnlyApiException.badRequest(
                    "INVALID_VEHICLE_RETENTION_SEC",
                    "vehicleRetentionSec는 1.2 이상 3.0 이하의 숫자여야 합니다.");
        }
        if (!Double.isFinite(value)
                || value < MIN_VEHICLE_RETENTION_SEC
                || value > MAX_VEHICLE_RETENTION_SEC) {
            throw WookParkingOnlyApiException.badRequest(
                    "INVALID_VEHICLE_RETENTION_SEC",
                    "vehicleRetentionSec는 1.2 이상 3.0 이하의 숫자여야 합니다.");
        }
        return value;
    }

    private static Double parseOptionalFiniteDouble(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
            return null;
        }
        double value = node.asDouble();
        return Double.isFinite(value) ? value : null;
    }

    private static String normalizeParkingEngine(String parkingEngine) {
        if (parkingEngine == null || parkingEngine.isBlank()) {
            return "geometry";
        }
        String normalized = parkingEngine.trim().toLowerCase(Locale.ROOT);
        if (!VALID_ENGINES.contains(normalized)) {
            throw WookParkingOnlyApiException.badRequest(
                    "INVALID_PARKING_ENGINE", "parkingEngine은 geometry 또는 slot만 지원합니다.");
        }
        return normalized;
    }

    private static String normalizePlate(String plateNumber) {
        if (plateNumber == null) {
            throw WookParkingOnlyApiException.badRequest("INVALID_PLATE_NUMBER", "차량 번호판을 입력해 주세요.");
        }
        String normalized = plateNumber.replaceAll("\\s+", "");
        if (normalized.isEmpty()) {
            throw WookParkingOnlyApiException.badRequest("INVALID_PLATE_NUMBER", "차량 번호판을 입력해 주세요.");
        }
        if (normalized.length() > 20) {
            throw WookParkingOnlyApiException.badRequest("INVALID_PLATE_NUMBER", "차량 번호판은 20자 이하여야 합니다.");
        }
        return normalized;
    }

    private static String normalizeStage(String rawStage, String fallback) {
        if (rawStage == null || rawStage.isBlank()) {
            return fallback;
        }
        String upper = rawStage.trim().toUpperCase(Locale.ROOT);
        return VALID_STAGES.contains(upper) ? upper : fallback;
    }

    private static Integer parseProgress(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
            return null;
        }
        double value = node.asDouble();
        if (!Double.isFinite(value)) {
            return null;
        }
        int rounded = (int) Math.round(value);
        return Math.max(0, Math.min(100, rounded));
    }

    private static boolean isNdjson(String contentType) {
        if (contentType == null) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.startsWith("application/x-ndjson") || lower.startsWith("application/ndjson");
    }

    private static Path copyToTempFile(MultipartFile file) throws IOException {
        String filename = safeFilename(file.getOriginalFilename(), "parking.mp4");
        int dot = filename.lastIndexOf('.');
        String ext = (dot >= 0 && dot < filename.length() - 1) ? filename.substring(dot) : ".mp4";
        if (ext.length() > 10 || !ext.matches("\\.[A-Za-z0-9]+")) {
            ext = ".mp4";
        }
        Path temp = Files.createTempFile("chagok-wook-parking-only-", ext);
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
        }
        return temp;
    }

    private static String safeFilename(String originalFilename, String fallback) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return fallback;
        }
        String name = originalFilename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.trim();
        return name.isEmpty() ? fallback : name;
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    private static String readShortBody(InputStream body) throws IOException {
        byte[] buf = new byte[1024];
        int n = body.read(buf);
        if (n <= 0) {
            return "";
        }
        return new String(buf, 0, n, UTF_8).trim();
    }

    private static String readLineUtf8(BufferedInputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        int b;
        while ((b = input.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                out.write(b);
            }
        }
        if (b == -1 && out.size() == 0) {
            return null;
        }
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("UTF-8 디코딩 오류", e);
        }
    }

    private record AdminBranchKey(Long adminId, Long branchId) {
    }

    private static final class SessionResultRow {
        final String analysisVehicleId;
        final Long seatId;
        final String seatNo;
        final String parkingStatus;
        final String permanentBlockReason;
        final Double videoTimeSec;
        ParkingRecordDto record;

        SessionResultRow(
                String analysisVehicleId,
                Long seatId,
                String seatNo,
                String parkingStatus,
                String permanentBlockReason,
                Double videoTimeSec) {
            this.analysisVehicleId = analysisVehicleId;
            this.seatId = seatId;
            this.seatNo = seatNo;
            this.parkingStatus = parkingStatus;
            this.permanentBlockReason = permanentBlockReason;
            this.videoTimeSec = videoTimeSec;
        }

        SessionResultRow copy() {
            SessionResultRow copy = new SessionResultRow(
                    analysisVehicleId, seatId, seatNo, parkingStatus, permanentBlockReason, videoTimeSec);
            copy.record = this.record;
            return copy;
        }
    }

    private static final class ParkingOnlySession {
        final String sessionId;
        final Long ownerAdminId;
        final Long branchId;
        final Long floorId;
        final Long zoneId;
        final String zoneName;
        final String parkingEngine;
        final ParkingOnlyAnalysisOptions analysisOptions;
        final PythonParkingOnlyOptions pythonOptions;
        final List<com.example.chagok.admin.model.dto.WookV2Dtos.ContextSeat> contextSeats;
        final com.example.chagok.admin.model.dto.WookV2Dtos.ZoneLayout storedLayout;
        final Path tempFile;
        final String filename;
        final MediaType mediaType;

        final Object stateLock = new Object();
        final Object saveLock = new Object();

        String status = "RUNNING";
        String stage = "RECEIVED";
        String message = "주차 분석 요청을 접수했습니다.";
        Integer progress = null;
        ErrorInfo error = null;
        long logSeq = 0;
        final Set<Long> seenEventSeqs = new HashSet<>();
        final List<AnalysisLogItem> analysisLogs = new ArrayList<>();
        final List<SessionResultRow> results = new ArrayList<>();
        final Map<String, SessionResultRow> resultsByVehicleId = new LinkedHashMap<>();
        volatile Instant finishedAt;

        private volatile CloseableHttpClient activeClient;
        private volatile HttpPost activeRequest;
        private volatile CloseableHttpResponse activeResponse;

        ParkingOnlySession(
                String sessionId,
                ZoneAnalysisContext context,
                String parkingEngine,
                ParkingOnlyAnalysisOptions analysisOptions,
                PythonParkingOnlyOptions pythonOptions,
                Path tempFile,
                String filename,
                MediaType mediaType) {
            this.sessionId = sessionId;
            this.ownerAdminId = context.adminId();
            this.branchId = context.branchId();
            this.floorId = context.floorId();
            this.zoneId = context.zoneId();
            this.zoneName = context.zoneName();
            this.parkingEngine = parkingEngine;
            this.analysisOptions = analysisOptions;
            this.pythonOptions = pythonOptions;
            this.contextSeats = context.seats();
            this.storedLayout = context.storedLayout();
            this.tempFile = tempFile;
            this.filename = filename;
            this.mediaType = mediaType;
        }

        void appendLog(String type, String stage, String message, Integer progress, Double videoTimeSec) {
            long seq = ++logSeq;
            analysisLogs.add(new AnalysisLogItem(
                    seq, type, stage, message, progress, videoTimeSec, LocalDateTime.now(SEOUL)));
            if (analysisLogs.size() > MAX_ANALYSIS_LOGS) {
                analysisLogs.remove(0);
            }
        }

        void registerUpstream(CloseableHttpClient client, HttpPost request, CloseableHttpResponse response) {
            this.activeClient = client;
            this.activeRequest = request;
            this.activeResponse = response;
        }

        void clearUpstream() {
            this.activeResponse = null;
            this.activeRequest = null;
            this.activeClient = null;
        }

        void abortUpstream() {
            HttpPost req = this.activeRequest;
            if (req != null) {
                req.cancel();
            }
            CloseableHttpResponse res = this.activeResponse;
            if (res != null) {
                res.close(CloseMode.IMMEDIATE);
            }
            CloseableHttpClient cli = this.activeClient;
            if (cli != null) {
                cli.close(CloseMode.IMMEDIATE);
            }
        }
    }
}
