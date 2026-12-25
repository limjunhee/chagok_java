package com.example.chagok.admin.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionError;
import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionStatusResponse;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.AnalyzeOutcome;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.AnalyzeStatus;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.DownloadOutcome;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.DownloadStatus;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.PythonEvent;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.StreamDecision;
import com.example.chagok.admin.service.WookLiveParkingPythonClient.StreamHandle;
import com.example.chagok.admin.service.WookLiveZoneContextService.AuthorizedLiveZoneContext;
import com.example.chagok.config.error.ApiErrorResponse;
import com.example.chagok.config.jwt.LoginUser;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class WookLiveParkingService {

    public static final String BASE_PATH = "/api/admin/wook-live-parking/v1";
    private static final String VIDEO_URL_PREFIX = BASE_PATH + "/sessions/";
    private static final MediaType VIDEO_MP4 = MediaType.parseMediaType("video/mp4");
    private static final Set<String> VALID_STAGES = Set.of("PLATE", "PARKING", "ENCODING");
    private static final int COPY_BUFFER_BYTES = 64 * 1024;

    private final WookLiveZoneContextService zoneContextService;
    private final WookLiveParkingPythonClient pythonClient;
    private final JsonMapper jsonMapper;

    private final int maxActiveSessions;
    private final int maxStoredSessions;
    private final int maxSeenSeqsPerSession;
    private final long maxInputVideoBytes;
    private final long maxResultFileBytes;
    private final long maxResultDiskBytes;
    private final Duration resultRetention;
    private final Duration failedSessionRetention;
    private final Path inputTempDirectory;
    private final Path resultDirectory;

    private final ExecutorService workerExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, LiveParkingSession> sessions = new ConcurrentHashMap<>();
    private final Object capacityLock = new Object();
    private final AtomicInteger activeSessionCount = new AtomicInteger(0);
    private final AtomicLong totalResultDiskBytes = new AtomicLong(0L);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookLiveParkingService(
            WookLiveZoneContextService zoneContextService,
            WookLiveParkingPythonClient pythonClient,
            JsonMapper jsonMapper,
            @Value("${app.wook-live-parking.max-active-sessions:4}") int maxActiveSessions,
            @Value("${app.wook-live-parking.worker-threads:2}") int workerThreads,
            @Value("${app.wook-live-parking.max-stored-sessions:50}") int maxStoredSessions,
            @Value("${app.wook-live-parking.max-seen-seqs:50000}") int maxSeenSeqsPerSession,
            @Value("${app.wook-live-parking.max-input-video-bytes:524288000}") long maxInputVideoBytes,
            @Value("${app.wook-live-parking.max-result-file-bytes:536870912}") long maxResultFileBytes,
            @Value("${app.wook-live-parking.max-result-disk-bytes:2147483648}") long maxResultDiskBytes,
            @Value("${app.wook-live-parking.result-retention:PT30M}") String resultRetention,
            @Value("${app.wook-live-parking.failed-session-retention:PT10M}") String failedSessionRetention,
            @Value("${app.wook-live-parking.cleanup-interval:PT1M}") String cleanupInterval,
            @Value("${app.wook-live-parking.input-temp-dir:}") String inputTempDir,
            @Value("${app.wook-live-parking.result-dir:}") String resultDir) {
        this.zoneContextService = zoneContextService;
        this.pythonClient = pythonClient;
        this.jsonMapper = jsonMapper;

        this.maxActiveSessions = Math.max(1, maxActiveSessions);
        int effectiveWorkers = Math.max(1, Math.min(workerThreads, this.maxActiveSessions));
        this.maxStoredSessions = Math.max(this.maxActiveSessions, maxStoredSessions);
        this.maxSeenSeqsPerSession = Math.max(100, maxSeenSeqsPerSession);
        this.maxInputVideoBytes = Math.max(1024L, maxInputVideoBytes);
        this.maxResultFileBytes = Math.max(1024L, maxResultFileBytes);
        this.maxResultDiskBytes = Math.max(this.maxResultFileBytes, maxResultDiskBytes);
        this.resultRetention = Duration.parse(resultRetention);
        this.failedSessionRetention = Duration.parse(failedSessionRetention);

        Path sysTemp = Path.of(System.getProperty("java.io.tmpdir"));
        this.inputTempDirectory = (inputTempDir == null || inputTempDir.isBlank())
                ? sysTemp.resolve("chagok-wook-live-parking-input")
                : Path.of(inputTempDir.trim());
        this.resultDirectory = (resultDir == null || resultDir.isBlank())
                ? sysTemp.resolve("chagok-wook-live-parking-results")
                : Path.of(resultDir.trim());

        this.workerExecutor = Executors.newFixedThreadPool(
                effectiveWorkers, daemonThreadFactory("wook-live-parking-worker-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("wook-live-parking-cleanup-"));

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
            throw WookLiveParkingException.serviceUnavailable("SERVER_SHUTTING_DOWN", "서버가 종료 중입니다.");
        }

        // 1) 인증 및 관리자 권한 먼저 확인
        verifyAdminOrTranslate(loginUser);

        // 2) 영상 검증
        validateUploadedVideo(plateVideo, "plateVideo");
        validateUploadedVideo(parkingVideo, "parkingVideo");

        // 3) 담당 지점·구역 권한 + 실제 DB 주차면과 등록 배치(0~1 정규화 polygon) 검증
        AuthorizedLiveZoneContext zoneContext = loadZoneContextOrTranslate(loginUser, zoneId);
        String parkingContextJson = writeJson(zoneContext.parkingContext());

        // 4) 세션 보관·동시 작업·디스크 용량 한도 확인
        synchronized (capacityLock) {
            cleanupExpiredSessions();
            if (sessions.size() >= maxStoredSessions) {
                evictOldestIdleFinishedSessions(sessions.size() - maxStoredSessions + 1, null);
            }
            if (sessions.size() >= maxStoredSessions) {
                throw WookLiveParkingException.tooManyRequests(
                        "SESSION_STORE_FULL", "실시간 주차분석 세션 보관 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.");
            }
            if (totalResultDiskBytes.get() >= maxResultDiskBytes) {
                reclaimResultDiskSpace(maxResultDiskBytes - 1L, null);
            }
            if (totalResultDiskBytes.get() >= maxResultDiskBytes) {
                throw WookLiveParkingException.insufficientStorage(
                        "RESULT_STORAGE_FULL", "결과 영상 저장 공간 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.");
            }
            if (!tryAcquireActiveSlot()) {
                throw WookLiveParkingException.tooManyRequests(
                        "CONCURRENCY_LIMIT_EXCEEDED", "동시 실시간 주차분석 작업 한도를 초과했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        String sessionId = UUID.randomUUID().toString();
        Path plateTemp = null;
        Path parkingTemp = null;
        LiveParkingSession session = null;
        boolean submitted = false;
        try {
            Files.createDirectories(inputTempDirectory);
            Files.createDirectories(resultDirectory);

            // 사용자 파일명을 경로에 직접 사용하지 않고 세션 UUID 기반 안전 경로만 사용한다.
            plateTemp = copyUploadedVideoToTemp(inputTempDirectory.resolve(sessionId + "-plate.mp4"), plateVideo);
            parkingTemp = copyUploadedVideoToTemp(inputTempDirectory.resolve(sessionId + "-parking.mp4"), parkingVideo);

            Path partVideoFile = resultDirectory.resolve(sessionId + ".mp4.part");
            Path finalVideoFile = resultDirectory.resolve(sessionId + ".mp4");

            session = new LiveParkingSession(
                    sessionId,
                    zoneContext.adminId(),
                    zoneContext.branchId(),
                    zoneContext.zoneId(),
                    parkingContextJson,
                    plateTemp,
                    parkingTemp,
                    partVideoFile,
                    finalVideoFile);

            sessions.put(sessionId, session);
            LiveParkingSession taskSession = session;
            session.workerFuture = workerExecutor.submit(() -> runSession(taskSession));
            submitted = true;

            return new SessionAcceptedResponse(sessionId, "QUEUED");
        } catch (WookLiveParkingException e) {
            throw e;
        } catch (IOException e) {
            throw new WookLiveParkingException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "TEMP_FILE_ERROR",
                    "업로드 영상을 임시 저장하지 못했습니다.");
        } finally {
            if (!submitted) {
                if (session != null) {
                    sessions.remove(session.sessionId, session);
                    releaseActiveSlotOnce(session);
                } else {
                    activeSessionCount.decrementAndGet();
                }
                deleteQuietly(plateTemp);
                deleteQuietly(parkingTemp);
            }
        }
    }

    public SessionStatusResponse getSessionStatus(LoginUser loginUser, String sessionId) {
        LiveParkingSession session = requireOwnedSession(loginUser, sessionId);
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveParkingException.sessionNotFound();
            }
            return session.toStatusResponse();
        }
    }

    public void streamResultVideo(
            LoginUser loginUser,
            String sessionId,
            String rangeHeader,
            boolean headOnly,
            HttpServletRequest request,
            HttpServletResponse response) {
        LiveParkingSession session = requireOwnedSession(loginUser, sessionId);

        Path videoPath;
        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveParkingException.sessionNotFound();
            }
            if (!"READY".equals(session.status)) {
                throw WookLiveParkingException.conflict(
                        "VIDEO_NOT_READY", "결과 영상이 아직 재생 가능한 상태(READY)가 아닙니다.");
            }
            videoPath = session.resultVideoFile;
            if (videoPath == null) {
                throw WookLiveParkingException.notFound(
                        "RESULT_VIDEO_NOT_FOUND", "결과 영상 파일을 찾을 수 없습니다.");
            }
            session.activeVideoReaders.incrementAndGet();
        }

        try {
            if (!Files.isRegularFile(videoPath)) {
                throw WookLiveParkingException.notFound(
                        "RESULT_VIDEO_NOT_FOUND", "결과 영상 파일이 존재하지 않거나 만료되었습니다.");
            }
            long fileLength;
            try {
                fileLength = Files.size(videoPath);
            } catch (IOException e) {
                throw WookLiveParkingException.notFound(
                        "RESULT_VIDEO_NOT_FOUND", "결과 영상 파일을 읽을 수 없습니다.");
            }
            if (fileLength <= 0L) {
                throw WookLiveParkingException.notFound(
                        "RESULT_VIDEO_NOT_FOUND", "결과 영상 파일이 비어 있습니다.");
            }

            if (rangeHeader == null || rangeHeader.isBlank()) {
                writeFullVideoResponse(videoPath, fileLength, headOnly, response);
                return;
            }

            ByteRange range = parseSingleByteRange(rangeHeader, fileLength);
            if (range == null) {
                writeRangeNotSatisfiable(fileLength, sessionId, headOnly, request, response);
                return;
            }

            writePartialVideoResponse(videoPath, fileLength, range, headOnly, response);
        } finally {
            session.activeVideoReaders.decrementAndGet();
        }
    }

    public SessionCancelResponse cancelSession(LoginUser loginUser, String sessionId) {
        LiveParkingSession session = requireOwnedSession(loginUser, sessionId);

        boolean performedCancel = false;
        String resultingStatus;
        StreamHandle handleToAbort = null;
        String pythonResultIdToClean = null;
        Path partToDelete = null;
        Path finalToDelete = null;

        synchronized (session.stateLock) {
            if (session.retired) {
                throw WookLiveParkingException.sessionNotFound();
            }
            if (session.canceled.get()) {
                return new SessionCancelResponse(session.sessionId, "CANCELED");
            }
            if (session.isTerminal()) {
                // 이미 READY 또는 FAILED로 확정된 세션은 취소로 상태를 뒤집지 않는다.
                return new SessionCancelResponse(session.sessionId, session.status);
            }

            session.canceled.set(true);
            session.status = "CANCELED";
            session.stage = null;
            session.videoUrl = null;
            session.error = null;
            session.finishedAt = Instant.now();
            handleToAbort = session.activeStreamHandle;
            session.activeStreamHandle = null;
            pythonResultIdToClean = session.pythonResultId;
            partToDelete = session.partVideoFile;
            finalToDelete = session.finalVideoFile;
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
            session.cleanupInputTempFiles();
            deleteQuietly(partToDelete);
            deleteQuietly(finalToDelete);
            if (pythonResultIdToClean != null) {
                schedulePythonResultDelete(session, pythonResultIdToClean);
            }
        }

        return new SessionCancelResponse(session.sessionId, resultingStatus);
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        cleanupExecutor.shutdownNow();
        for (LiveParkingSession session : sessions.values()) {
            session.canceled.set(true);
            session.abortActiveStreamHandle();
            Future<?> future = session.workerFuture;
            if (future != null) {
                future.cancel(true);
            }
            session.cleanupInputTempFiles();
            deleteQuietly(session.partVideoFile);
            long freed = session.detachAndDeleteResultVideo();
            if (freed > 0L) {
                totalResultDiskBytes.addAndGet(-freed);
            }
        }
        sessions.clear();
        workerExecutor.shutdownNow();
    }

    private void runSession(LiveParkingSession session) {
        String pythonResultId = null;
        try {
            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isTerminal()) {
                    return;
                }
                session.status = "ANALYZING";
            }

            // 1) Python 분석 + NDJSON 진행 스트림 수신
            StreamHandle analyzeHandle = new StreamHandle();
            if (!session.activateStreamHandle(analyzeHandle)) {
                return;
            }
            AnalyzeOutcome analyzeOutcome;
            try {
                analyzeOutcome = pythonClient.analyze(
                        session.sessionId,
                        session.plateTempFile,
                        "plate.mp4",
                        VIDEO_MP4,
                        session.parkingTempFile,
                        "parking.mp4",
                        VIDEO_MP4,
                        session.parkingContextJson,
                        analyzeHandle,
                        event -> handlePythonEvent(session, event));
            } finally {
                session.clearStreamHandle(analyzeHandle);
                // 원본 입력 임시 파일은 분석 호출이 끝나면 즉시 정리한다(재생 결과 파일과 수명 분리).
                session.cleanupInputTempFiles();
            }

            if (session.canceled.get() || analyzeOutcome.status() == AnalyzeStatus.CANCELED) {
                return;
            }
            if (analyzeOutcome.status() == AnalyzeStatus.HANDLED_FAILURE) {
                return;
            }
            if (analyzeOutcome.status() != AnalyzeStatus.READY) {
                failSession(
                        session,
                        analyzeOutcome.errorCode() != null ? analyzeOutcome.errorCode() : "ANALYSIS_FAILED",
                        analyzeOutcome.errorMessage() != null
                                ? analyzeOutcome.errorMessage()
                                : "Python 실시간 주차분석에 실패했습니다.");
                return;
            }

            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isTerminal()) {
                    pythonResultId = session.pythonResultId;
                    return;
                }
                pythonResultId = session.pythonResultId;
                // 결과 MP4를 완전히 다운로드·검증하기 전까지는 절대 READY로 전환하지 않는다.
                session.status = "ENCODING";
                session.stage = "ENCODING";
            }

            if (!WookLiveParkingPythonClient.isValidResultId(pythonResultId)) {
                failSession(session, "INVALID_RESULT_ID", "Python이 유효한 result_id를 반환하지 않았습니다.");
                return;
            }

            // 2) Python 결과 MP4를 Spring 소유 결과 디렉터리의 .part 파일로 스트리밍 다운로드
            StreamHandle downloadHandle = new StreamHandle();
            if (!session.activateStreamHandle(downloadHandle)) {
                return;
            }
            DownloadOutcome downloadOutcome;
            try {
                downloadOutcome = pythonClient.downloadResultVideo(
                        pythonResultId,
                        session.partVideoFile,
                        maxResultFileBytes,
                        downloadHandle);
            } finally {
                session.clearStreamHandle(downloadHandle);
            }

            if (session.canceled.get() || downloadOutcome.status() == DownloadStatus.CANCELED) {
                deleteQuietly(session.partVideoFile);
                return;
            }
            if (downloadOutcome.status() != DownloadStatus.SUCCESS) {
                deleteQuietly(session.partVideoFile);
                failSession(
                        session,
                        downloadOutcome.errorCode() != null ? downloadOutcome.errorCode() : "RESULT_DOWNLOAD_FAILED",
                        downloadOutcome.errorMessage() != null
                                ? downloadOutcome.errorMessage()
                                : "Python 결과 영상 다운로드에 실패했습니다.");
                return;
            }

            long downloadedBytes = downloadOutcome.bytesWritten();

            // 3) 결과 디스크 보관 한도 확보
            synchronized (capacityLock) {
                long targetMaxBeforeAdd = maxResultDiskBytes - downloadedBytes;
                if (totalResultDiskBytes.get() > targetMaxBeforeAdd) {
                    reclaimResultDiskSpace(targetMaxBeforeAdd, session.sessionId);
                }
                if (totalResultDiskBytes.get() + downloadedBytes > maxResultDiskBytes) {
                    deleteQuietly(session.partVideoFile);
                    failSession(
                            session,
                            "RESULT_STORAGE_FULL",
                            "결과 영상 디스크 보관 한도를 초과하여 저장할 수 없습니다.");
                    return;
                }
            }

            if (session.canceled.get()) {
                deleteQuietly(session.partVideoFile);
                return;
            }

            // 4) 완료된 .part 파일을 최종 경로로 원자적 이동 후, 취소 경합을 lock 안에서 검사해 READY 확정
            moveResultFile(session.partVideoFile, session.finalVideoFile);

            boolean committedReady;
            synchronized (session.stateLock) {
                if (session.canceled.get() || session.isTerminal()) {
                    committedReady = false;
                } else {
                    session.resultVideoFile = session.finalVideoFile;
                    session.resultVideoSize = downloadedBytes;
                    session.status = "READY";
                    session.stage = null;
                    session.videoUrl = VIDEO_URL_PREFIX + session.sessionId + "/video";
                    session.error = null;
                    session.finishedAt = Instant.now();
                    totalResultDiskBytes.addAndGet(downloadedBytes);
                    committedReady = true;
                }
            }

            if (!committedReady) {
                deleteQuietly(session.finalVideoFile);
                deleteQuietly(session.partVideoFile);
            }
        } catch (Throwable unexpected) {
            deleteQuietly(session.partVideoFile);
            if (!session.canceled.get()) {
                log.error("실시간 주차분석 처리 중 예기치 못한 오류: sessionId={}", session.sessionId, unexpected);
                String msg = unexpected.getMessage() == null || unexpected.getMessage().isBlank()
                        ? "실시간 주차분석 처리 중 내부 오류가 발생했습니다."
                        : unexpected.getMessage();
                failSession(session, "INTERNAL_ERROR", msg);
            }
        } finally {
            session.abortActiveStreamHandle();
            session.cleanupInputTempFiles();
            deleteQuietly(session.partVideoFile);
            synchronized (session.stateLock) {
                if (pythonResultId == null) {
                    pythonResultId = session.pythonResultId;
                }
                if (!"READY".equals(session.status) && session.resultVideoFile == null) {
                    deleteQuietly(session.finalVideoFile);
                }
            }
            releaseActiveSlotOnce(session);
            if (pythonResultId != null) {
                // Spring이 결과 파일을 확보했거나 취소/실패한 뒤 Python 측 결과 파일 정리를 시도한다.
                deletePythonResultOnce(session, pythonResultId);
            }
        }
    }

    private StreamDecision handlePythonEvent(LiveParkingSession session, PythonEvent event) {
        synchronized (session.stateLock) {
            if (session.canceled.get() || session.isTerminal()) {
                return StreamDecision.CANCELED;
            }
            if (session.seenSeqs.contains(event.seq())) {
                return StreamDecision.CONTINUE;
            }
            if (session.seenSeqs.size() >= maxSeenSeqsPerSession) {
                failSessionLocked(
                        session,
                        "SEQ_LIMIT_EXCEEDED",
                        "Python 진행 이벤트 시퀀스 한도(" + maxSeenSeqsPerSession + ")를 초과했습니다.");
                return StreamDecision.HANDLED_FAILURE;
            }
            session.seenSeqs.add(event.seq());

            return switch (event.type()) {
                case "progress" -> handleProgressLocked(session, event.data());
                case "ready" -> handleReadyLocked(session, event.data());
                case "error" -> handleErrorLocked(session, event.data());
                default -> StreamDecision.CONTINUE;
            };
        }
    }

    private StreamDecision handleProgressLocked(LiveParkingSession session, JsonNode data) {
        String rawStage = data.path("stage").asString("").trim().toUpperCase(Locale.ROOT);
        if (!VALID_STAGES.contains(rawStage)) {
            failSessionLocked(session, "INVALID_EVENT", "progress 이벤트의 stage 값이 올바르지 않습니다: " + rawStage);
            return StreamDecision.HANDLED_FAILURE;
        }

        Integer processedFrames = parseOptionalNonNegativeInt(data.path("processed_frames"), "processed_frames");
        if (processedFrames != null && processedFrames < 0) {
            failSessionLocked(session, "INVALID_EVENT", "progress 이벤트의 processed_frames가 올바르지 않습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }
        Integer totalFrames = parseOptionalNonNegativeInt(data.path("total_frames"), "total_frames");
        if (totalFrames != null && totalFrames < 0) {
            failSessionLocked(session, "INVALID_EVENT", "progress 이벤트의 total_frames가 올바르지 않습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }

        session.stage = rawStage;
        session.status = "ENCODING".equals(rawStage) ? "ENCODING" : "ANALYZING";
        if (processedFrames != null) {
            session.processedFrames = processedFrames;
        }
        if (totalFrames != null) {
            session.totalFrames = totalFrames;
        }
        return StreamDecision.CONTINUE;
    }

    private StreamDecision handleReadyLocked(LiveParkingSession session, JsonNode data) {
        String resultId = data.path("result_id").asString("").trim();
        if (!WookLiveParkingPythonClient.isValidResultId(resultId)) {
            failSessionLocked(session, "INVALID_RESULT_ID", "ready 이벤트의 result_id가 유효하지 않습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }

        JsonNode mimeNode = data.path("mime_type");
        if (!mimeNode.isMissingNode() && !mimeNode.isNull()) {
            String mime = mimeNode.asString("").trim().toLowerCase(Locale.ROOT);
            if (!"video/mp4".equals(mime)) {
                failSessionLocked(session, "INVALID_EVENT", "ready 이벤트의 mime_type이 video/mp4가 아닙니다: " + mime);
                return StreamDecision.HANDLED_FAILURE;
            }
        }

        JsonNode widthNode = data.path("width");
        if (!widthNode.isMissingNode() && !widthNode.isNull()
                && (!widthNode.isIntegralNumber() || widthNode.asInt() <= 0)) {
            failSessionLocked(session, "INVALID_EVENT", "ready 이벤트의 width가 올바르지 않습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }
        JsonNode heightNode = data.path("height");
        if (!heightNode.isMissingNode() && !heightNode.isNull()
                && (!heightNode.isIntegralNumber() || heightNode.asInt() <= 0)) {
            failSessionLocked(session, "INVALID_EVENT", "ready 이벤트의 height가 올바르지 않습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }
        JsonNode durationNode = data.path("duration_ms");
        if (!durationNode.isMissingNode() && !durationNode.isNull()
                && (!durationNode.isNumber() || !Double.isFinite(durationNode.asDouble())
                        || durationNode.asDouble() < 0.0)) {
            failSessionLocked(session, "INVALID_EVENT", "ready 이벤트의 duration_ms가 올바르지 않습니다.");
            return StreamDecision.HANDLED_FAILURE;
        }

        session.pythonResultId = resultId;
        session.status = "ENCODING";
        session.stage = "ENCODING";
        return StreamDecision.READY;
    }

    private StreamDecision handleErrorLocked(LiveParkingSession session, JsonNode data) {
        String code = data.path("code").asString("PYTHON_ERROR").trim();
        if (code.isBlank()) {
            code = "PYTHON_ERROR";
        }
        String message = data.path("message").asString("Python 실시간 주차분석 중 오류가 발생했습니다.").trim();
        if (message.isBlank()) {
            message = "Python 실시간 주차분석 중 오류가 발생했습니다.";
        }
        failSessionLocked(session, code, message);
        return StreamDecision.HANDLED_FAILURE;
    }

    private void failSession(LiveParkingSession session, String code, String message) {
        synchronized (session.stateLock) {
            failSessionLocked(session, code, message);
        }
    }

    private void failSessionLocked(LiveParkingSession session, String code, String message) {
        if (session.canceled.get() || session.isTerminal()) {
            return;
        }
        session.status = "FAILED";
        session.stage = null;
        session.videoUrl = null;
        session.error = new SessionError(code, message);
        session.finishedAt = Instant.now();
    }

    private void schedulePythonResultDelete(LiveParkingSession session, String resultId) {
        if (shuttingDown.get()) {
            return;
        }
        try {
            cleanupExecutor.execute(() -> deletePythonResultOnce(session, resultId));
        } catch (RuntimeException rejected) {
            deletePythonResultOnce(session, resultId);
        }
    }

    private void deletePythonResultOnce(LiveParkingSession session, String resultId) {
        if (resultId == null || resultId.isBlank()) {
            return;
        }
        if (session.pythonResultDeleteAttempted.compareAndSet(false, true)) {
            pythonClient.deleteResultBestEffort(resultId);
        }
    }

    private void writeFullVideoResponse(
            Path videoPath,
            long fileLength,
            boolean headOnly,
            HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(VIDEO_MP4.toString());
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentLengthLong(fileLength);
        if (headOnly) {
            return;
        }
        streamFileRegion(videoPath, 0L, fileLength, response);
    }

    private void writePartialVideoResponse(
            Path videoPath,
            long fileLength,
            ByteRange range,
            boolean headOnly,
            HttpServletResponse response) {
        long contentLength = range.end() - range.start() + 1L;
        response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
        response.setContentType(VIDEO_MP4.toString());
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader(HttpHeaders.CONTENT_RANGE,
                "bytes " + range.start() + "-" + range.end() + "/" + fileLength);
        response.setContentLengthLong(contentLength);
        if (headOnly) {
            return;
        }
        streamFileRegion(videoPath, range.start(), contentLength, response);
    }

    private void writeRangeNotSatisfiable(
            long fileLength,
            String sessionId,
            boolean headOnly,
            HttpServletRequest request,
            HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + fileLength);
        if (headOnly) {
            return;
        }
        response.setContentType("application/json;charset=UTF-8");
        ApiErrorResponse errorBody = new ApiErrorResponse(
                HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value(),
                HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.name(),
                "요청한 Range 범위가 영상 크기와 맞지 않습니다.",
                request.getRequestURI(),
                "INVALID_RANGE",
                sessionId,
                null);
        try {
            jsonMapper.writeValue(response.getWriter(), errorBody);
        } catch (IOException ignored) {
        }
    }

    private static void streamFileRegion(
            Path videoPath,
            long startOffset,
            long length,
            HttpServletResponse response) {
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        ByteBuffer byteBuffer = ByteBuffer.wrap(buffer);
        try (FileChannel channel = FileChannel.open(videoPath, StandardOpenOption.READ)) {
            channel.position(startOffset);
            OutputStream out = response.getOutputStream();
            long remaining = length;
            while (remaining > 0L) {
                int toRead = (int) Math.min(buffer.length, remaining);
                byteBuffer.clear();
                byteBuffer.limit(toRead);
                int read = channel.read(byteBuffer);
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
        } catch (IOException clientDisconnected) {
            // 브라우저 탐색(seek)이나 탭 종료로 인한 연결 중단은 정상 흐름이다.
        }
    }

    static ByteRange parseSingleByteRange(String header, long fileLength) {
        if (header == null || fileLength <= 0L) {
            return null;
        }
        String trimmed = header.trim();
        if (!trimmed.startsWith("bytes=")) {
            return null;
        }
        String spec = trimmed.substring("bytes=".length()).trim();
        if (spec.isEmpty() || spec.contains(",")) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) {
            return null;
        }
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();

        try {
            if (startPart.isEmpty()) {
                // suffix-byte-range: bytes=-N
                if (endPart.isEmpty()) {
                    return null;
                }
                long suffixLength = Long.parseLong(endPart);
                if (suffixLength <= 0L) {
                    return null;
                }
                long start = Math.max(0L, fileLength - suffixLength);
                return new ByteRange(start, fileLength - 1L);
            }

            long start = Long.parseLong(startPart);
            if (start < 0L || start >= fileLength) {
                return null;
            }
            if (endPart.isEmpty()) {
                // open-ended: bytes=N-
                return new ByteRange(start, fileLength - 1L);
            }
            long end = Long.parseLong(endPart);
            if (end < start) {
                return null;
            }
            long effectiveEnd = Math.min(end, fileLength - 1L);
            return new ByteRange(start, effectiveEnd);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void cleanupExpiredSessionsSafe() {
        try {
            cleanupExpiredSessions();
        } catch (Throwable t) {
            log.warn("실시간 주차분석 만료 세션·결과 정리 중 오류", t);
        }
    }

    void cleanupExpiredSessions() {
        Instant now = Instant.now();
        Instant readyCutoff = now.minus(resultRetention);
        Instant failedCutoff = now.minus(failedSessionRetention);
        List<LiveParkingSession> idleFinished = new ArrayList<>();

        for (LiveParkingSession session : sessions.values()) {
            Instant finishedAt;
            String statusSnapshot;
            synchronized (session.stateLock) {
                if (!session.isTerminal() || session.finishedAt == null) {
                    continue;
                }
                if (session.activeVideoReaders.get() > 0) {
                    continue;
                }
                finishedAt = session.finishedAt;
                statusSnapshot = session.status;
            }

            Instant cutoff = "READY".equals(statusSnapshot) ? readyCutoff : failedCutoff;
            if (finishedAt.isBefore(cutoff)) {
                evictSession(session);
            } else {
                idleFinished.add(session);
            }
        }

        if (sessions.size() > maxStoredSessions && !idleFinished.isEmpty()) {
            idleFinished.sort(Comparator.comparing(LiveParkingSession::getFinishedAtSafe));
            int toRemove = sessions.size() - maxStoredSessions;
            for (int i = 0; i < idleFinished.size() && toRemove > 0; i++) {
                if (evictSession(idleFinished.get(i))) {
                    toRemove--;
                }
            }
        }
    }

    private void evictOldestIdleFinishedSessions(int count, String excludeSessionId) {
        List<LiveParkingSession> candidates = new ArrayList<>();
        for (LiveParkingSession session : sessions.values()) {
            if (session.sessionId.equals(excludeSessionId)) {
                continue;
            }
            synchronized (session.stateLock) {
                if (session.isTerminal() && session.finishedAt != null && session.activeVideoReaders.get() == 0) {
                    candidates.add(session);
                }
            }
        }
        candidates.sort(Comparator.comparing(LiveParkingSession::getFinishedAtSafe));
        int removed = 0;
        for (LiveParkingSession candidate : candidates) {
            if (removed >= count) {
                break;
            }
            if (evictSession(candidate)) {
                removed++;
            }
        }
    }

    private void reclaimResultDiskSpace(long targetMaxBytes, String excludeSessionId) {
        List<LiveParkingSession> readyCandidates = new ArrayList<>();
        for (LiveParkingSession session : sessions.values()) {
            if (session.sessionId.equals(excludeSessionId)) {
                continue;
            }
            synchronized (session.stateLock) {
                if ("READY".equals(session.status)
                        && session.resultVideoFile != null
                        && session.activeVideoReaders.get() == 0) {
                    readyCandidates.add(session);
                }
            }
        }
        readyCandidates.sort(Comparator.comparing(LiveParkingSession::getFinishedAtSafe));
        for (LiveParkingSession candidate : readyCandidates) {
            if (totalResultDiskBytes.get() <= targetMaxBytes) {
                break;
            }
            evictSession(candidate);
        }
    }

    private boolean evictSession(LiveParkingSession session) {
        long freedBytes;
        synchronized (session.stateLock) {
            if (!session.isTerminal() || session.activeVideoReaders.get() > 0) {
                return false;
            }
            if (session.retired) {
                return false;
            }
            session.retired = true;
            freedBytes = session.detachAndDeleteResultVideoLocked();
        }
        sessions.remove(session.sessionId, session);
        session.cleanupInputTempFiles();
        deleteQuietly(session.partVideoFile);
        if (freedBytes > 0L) {
            totalResultDiskBytes.addAndGet(-freedBytes);
        }
        return true;
    }

    private LiveParkingSession requireOwnedSession(LoginUser loginUser, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            verifyAdminOrTranslate(loginUser);
            throw WookLiveParkingException.sessionNotFound();
        }
        LiveParkingSession session = sessions.get(sessionId);
        if (session == null) {
            verifyAdminOrTranslate(loginUser);
            throw WookLiveParkingException.sessionNotFound();
        }
        try {
            zoneContextService.verifyAdminSessionOwnership(loginUser, session.ownerAdminId, session.branchId);
        } catch (WookLiveAnalysisException e) {
            throw WookLiveParkingException.forbidden(
                    "LIVE_PARKING_SESSION_FORBIDDEN", "본인이 시작한 담당 지점의 실시간 주차분석 세션만 접근할 수 있습니다.");
        }
        return session;
    }

    private void verifyAdminOrTranslate(LoginUser loginUser) {
        try {
            zoneContextService.verifyAdmin(loginUser);
        } catch (WookLiveAnalysisException e) {
            throw WookLiveParkingException.from(e);
        }
    }

    private AuthorizedLiveZoneContext loadZoneContextOrTranslate(LoginUser loginUser, Long zoneId) {
        try {
            return zoneContextService.loadAuthorizedZoneContext(loginUser, zoneId);
        } catch (WookLiveAnalysisException e) {
            throw WookLiveParkingException.from(e);
        }
    }

    private void validateUploadedVideo(MultipartFile file, String fieldName) {
        if (file == null || file.isEmpty()) {
            throw WookLiveParkingException.badRequest(
                    "INVALID_VIDEO_FILE", fieldName + " 영상 파일이 필요합니다.");
        }
        if (file.getSize() > maxInputVideoBytes) {
            throw WookLiveParkingException.payloadTooLarge(
                    "VIDEO_FILE_TOO_LARGE",
                    fieldName + " 영상 크기가 허용 한도(" + maxInputVideoBytes + " bytes)를 초과했습니다.");
        }
    }

    private Path copyUploadedVideoToTemp(Path target, MultipartFile file) throws IOException {
        long written = 0L;
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        boolean ok = false;
        try (InputStream in = file.getInputStream();
                OutputStream out = Files.newOutputStream(
                        target,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                written += read;
                if (written > maxInputVideoBytes) {
                    throw WookLiveParkingException.payloadTooLarge(
                            "VIDEO_FILE_TOO_LARGE",
                            "업로드 영상 크기가 허용 한도(" + maxInputVideoBytes + " bytes)를 초과했습니다.");
                }
                out.write(buffer, 0, read);
            }
            out.flush();
            if (written <= 0L) {
                throw WookLiveParkingException.badRequest("INVALID_VIDEO_FILE", "비어 있는 영상 파일은 업로드할 수 없습니다.");
            }
            ok = true;
            return target;
        } finally {
            if (!ok) {
                deleteQuietly(target);
            }
        }
    }

    private static void moveResultFile(Path sourcePart, Path targetFinal) throws IOException {
        try {
            Files.move(sourcePart, targetFinal, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(sourcePart, targetFinal, StandardCopyOption.REPLACE_EXISTING);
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

    private void releaseActiveSlotOnce(LiveParkingSession session) {
        if (session.activeSlotReleased.compareAndSet(false, true)) {
            activeSessionCount.decrementAndGet();
        }
    }

    private static Integer parseOptionalNonNegativeInt(JsonNode node, String fieldName) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber()) {
            return -1;
        }
        long val = node.asLong();
        if (val < 0L || val > Integer.MAX_VALUE) {
            return -1;
        }
        return (int) val;
    }

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    record ByteRange(long start, long end) {
    }

    static final class LiveParkingSession {
        final String sessionId;
        final Long ownerAdminId;
        final Long branchId;
        final Long zoneId;
        final String parkingContextJson;
        final Path plateTempFile;
        final Path parkingTempFile;
        final Path partVideoFile;
        final Path finalVideoFile;

        final Object stateLock = new Object();
        final AtomicBoolean canceled = new AtomicBoolean(false);
        final AtomicBoolean activeSlotReleased = new AtomicBoolean(false);
        final AtomicBoolean pythonResultDeleteAttempted = new AtomicBoolean(false);
        final AtomicInteger activeVideoReaders = new AtomicInteger(0);
        final Set<Long> seenSeqs = new HashSet<>();

        volatile Future<?> workerFuture;
        StreamHandle activeStreamHandle;

        String status = "QUEUED";
        String stage;
        Integer processedFrames = 0;
        Integer totalFrames;
        String videoUrl;
        SessionError error;
        String pythonResultId;
        Path resultVideoFile;
        long resultVideoSize;
        Instant finishedAt;
        boolean retired;

        LiveParkingSession(
                String sessionId,
                Long ownerAdminId,
                Long branchId,
                Long zoneId,
                String parkingContextJson,
                Path plateTempFile,
                Path parkingTempFile,
                Path partVideoFile,
                Path finalVideoFile) {
            this.sessionId = sessionId;
            this.ownerAdminId = ownerAdminId;
            this.branchId = branchId;
            this.zoneId = zoneId;
            this.parkingContextJson = parkingContextJson;
            this.plateTempFile = plateTempFile;
            this.parkingTempFile = parkingTempFile;
            this.partVideoFile = partVideoFile;
            this.finalVideoFile = finalVideoFile;
        }

        boolean isTerminal() {
            return "READY".equals(status) || "FAILED".equals(status) || "CANCELED".equals(status);
        }

        Instant getFinishedAtSafe() {
            synchronized (stateLock) {
                return finishedAt == null ? Instant.EPOCH : finishedAt;
            }
        }

        boolean activateStreamHandle(StreamHandle handle) {
            synchronized (stateLock) {
                if (canceled.get() || isTerminal()) {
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

        void cleanupInputTempFiles() {
            deleteQuietly(plateTempFile);
            deleteQuietly(parkingTempFile);
        }

        long detachAndDeleteResultVideo() {
            synchronized (stateLock) {
                return detachAndDeleteResultVideoLocked();
            }
        }

        long detachAndDeleteResultVideoLocked() {
            Path file = this.resultVideoFile;
            long size = this.resultVideoSize;
            this.resultVideoFile = null;
            this.resultVideoSize = 0L;
            if (file != null) {
                deleteQuietly(file);
                return size;
            }
            return 0L;
        }

        SessionStatusResponse toStatusResponse() {
            return new SessionStatusResponse(
                    sessionId,
                    status,
                    stage,
                    processedFrames,
                    totalFrames,
                    videoUrl,
                    error);
        }
    }
}
