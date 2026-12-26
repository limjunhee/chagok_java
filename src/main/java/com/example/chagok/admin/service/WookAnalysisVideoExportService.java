package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportAcceptedResponse;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportErrorInfo;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportStatusResponse;
import com.example.chagok.admin.model.entity.WookAnalysisVideoExportEntity;
import com.example.chagok.admin.repository.WookAnalysisVideoExportRepository;
import com.example.chagok.admin.service.WookAnalysisVideoExportClient.RenderHandle;
import com.example.chagok.admin.service.WookAnalysisVideoExportClient.RenderOutcome;

/**
 * 실시간 입차·출차 분석 세션의 분석 영상(MP4) 생성·다운로드 전용 서비스.
 * - 기존 분석 실행기/큐와 완전히 분리된 제한 큐(기본 동시 실행 1개)로 동작
 * - 완료된 세션의 원본 영상과 확정된 불변 타임라인 JSON만 사용해 Python 렌더링을 호출
 * - 동일 세션·동일 결과 해시의 중복 요청은 기존 작업/파일을 재사용
 * - 다운로드·조회 과정에서 입차/출차/정산 DB를 변경하지 않음
 */
@Service
@Slf4j
public class WookAnalysisVideoExportService {

    private static final int STREAM_BUFFER_BYTES = 64 * 1024;
    private static final List<String> REUSABLE_STATUSES = List.of(
            WookAnalysisVideoExportEntity.STATUS_QUEUED,
            WookAnalysisVideoExportEntity.STATUS_RENDERING,
            WookAnalysisVideoExportEntity.STATUS_READY);
    private static final List<String> IN_FLIGHT_STATUSES = List.of(
            WookAnalysisVideoExportEntity.STATUS_QUEUED,
            WookAnalysisVideoExportEntity.STATUS_RENDERING);

    private final WookAnalysisVideoExportRepository exportRepository;
    private final WookAnalysisVideoExportClient exportClient;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    private final Path exportDirectory;
    private final long maxExportFileBytes;
    private final long maxDiskBytes;
    private final Duration retention;

    private final ThreadPoolExecutor renderExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, Object> sessionLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RenderHandle> activeRenderHandles = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> activeDownloaders = new ConcurrentHashMap<>();
    private final Object diskLock = new Object();
    private final AtomicLong trackedDiskBytes = new AtomicLong(0L);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookAnalysisVideoExportService(
            WookAnalysisVideoExportRepository exportRepository,
            WookAnalysisVideoExportClient exportClient,
            TransactionTemplate transactionTemplate,
            Clock clock,
            @Value("${app.wook-export.storage-dir:}") String storageDir,
            @Value("${app.wook-export.max-concurrency:1}") int maxConcurrency,
            @Value("${app.wook-export.max-queue-size:10}") int maxQueueSize,
            @Value("${app.wook-export.max-export-file-bytes:1073741824}") long maxExportFileBytes,
            @Value("${app.wook-export.max-disk-bytes:4294967296}") long maxDiskBytes,
            @Value("${app.wook-export.retention:PT1H}") String retention,
            @Value("${app.wook-export.cleanup-interval:PT1M}") String cleanupInterval) {
        this.exportRepository = exportRepository;
        this.exportClient = exportClient;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;

        Path sysTemp = Path.of(System.getProperty("java.io.tmpdir"));
        this.exportDirectory = (storageDir == null || storageDir.isBlank())
                ? sysTemp.resolve("chagok-wook-analysis-export")
                : Path.of(storageDir.trim());

        int concurrency = Math.max(1, maxConcurrency);
        int queueCapacity = Math.max(1, maxQueueSize);
        this.maxExportFileBytes = Math.max(1024L, maxExportFileBytes);
        this.maxDiskBytes = Math.max(this.maxExportFileBytes, maxDiskBytes);
        this.retention = Duration.parse(retention);

        this.renderExecutor = new ThreadPoolExecutor(
                concurrency,
                concurrency,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                daemonThreadFactory("wook-export-render-"));
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("wook-export-cleanup-"));

        long cleanupPeriodMs = Math.max(1_000L, Duration.parse(cleanupInterval).toMillis());
        this.cleanupExecutor.scheduleWithFixedDelay(
                this::cleanupExpiredExportsSafe,
                cleanupPeriodMs,
                cleanupPeriodMs,
                TimeUnit.MILLISECONDS);
    }

    /**
     * 서버 재시작 시 상태 복구:
     * - 이전 프로세스의 QUEUED/RENDERING 작업은 FAILED(SERVER_RESTARTED)로 전환
     * - 남아 있는 미완성 .mp4.part 임시 파일 정리
     * - 메모리 기반 입차(entry) 세션의 READY 내보내기 및 만료/파일 유실 READY 내보내기는 EXPIRED 처리
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartupSafe() {
        try {
            recoverOnStartup();
        } catch (RuntimeException e) { // 정리 작업이 실패해도 서버는 켜져야 한다
            log.warn("분석 영상 작업 복구 실패", e);
        }
    }

    public void recoverOnStartup() {
        cleanupOrphanPartFiles();
        LocalDateTime now = nowSeoul();

        List<WookAnalysisVideoExportEntity> inFlight = exportRepository.findByStatusIn(IN_FLIGHT_STATUSES);
        if (inFlight != null) {
            for (WookAnalysisVideoExportEntity job : inFlight) {
                String exportId = job.getExportId();
                transactionTemplate.executeWithoutResult(tx ->
                        exportRepository.findById(exportId).ifPresent(entity -> {
                            if (IN_FLIGHT_STATUSES.contains(entity.getStatus())) {
                                entity.setStatus(WookAnalysisVideoExportEntity.STATUS_FAILED);
                                entity.setErrorCode("SERVER_RESTARTED");
                                entity.setErrorMessage("서버 재시작으로 분석 영상 생성 작업이 중단되었습니다. 다시 요청해 주세요.");
                                entity.setOutputFilePath(null);
                                entity.setOutputSizeBytes(null);
                                entity.setUpdatedAt(now);
                                exportRepository.saveAndFlush(entity);
                            }
                        }));
                deleteQuietly(exportDirectory.resolve(exportId + ".mp4.part"));
            }
        }

        long restoredDiskBytes = 0L;
        List<WookAnalysisVideoExportEntity> readyJobs =
                exportRepository.findByStatusOrderByCompletedAtAscCreatedAtAsc(WookAnalysisVideoExportEntity.STATUS_READY);
        if (readyJobs != null) {
            for (WookAnalysisVideoExportEntity job : readyJobs) {
                Path file = job.getOutputFilePath() == null ? null : Path.of(job.getOutputFilePath());
                boolean expiredByRestart = WookAnalysisVideoExportEntity.TYPE_ENTRY.equals(job.getAnalysisType());
                boolean expiredByTime = job.getExpiresAt() != null && !job.getExpiresAt().isAfter(now);
                boolean missingFile = file == null || !Files.isRegularFile(file);
                if (expiredByRestart || expiredByTime || missingFile) {
                    markExpiredAndDeleteFile(job.getExportId(), file);
                } else {
                    try {
                        restoredDiskBytes += Files.size(file);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        trackedDiskBytes.set(restoredDiskBytes);
    }

    /**
     * 명시적 분석 영상 생성 요청.
     * 동일 세션·동일 확정 결과(resultHash)의 QUEUED/RENDERING/READY 작업이 있으면 재사용한다.
     */
    public ExportAcceptedResponse createOrReuseExport(ExportSourceRequest req) {
        if (shuttingDown.get()) {
            releaseQuietly(req.sourceLease());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "서버가 종료 중입니다.");
        }

        boolean leaseTransferred = false;
        try {
            if (req.videoFile() == null || !Files.isRegularFile(req.videoFile()) || !Files.isReadable(req.videoFile())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "원본 영상 파일이 만료되었거나 접근할 수 없습니다.");
            }
            if (req.timelineFile() == null || !Files.isRegularFile(req.timelineFile()) || !Files.isReadable(req.timelineFile())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "확정된 타임라인 파일이 만료되었거나 접근할 수 없습니다.");
            }

            // 확정된 불변 타임라인 파일 해시로 결과 지문 고정 (이후 DB 변동과 무관하게 당시 분석 결과 고정)
            String resultHash = computeResultHash(req.analysisType(), req.sessionId(), req.timelineFile());
            Object lock = sessionLocks.computeIfAbsent(req.analysisType() + ":" + req.sessionId(), ignored -> new Object());

            synchronized (lock) {
                Optional<WookAnalysisVideoExportEntity> existingOpt = exportRepository
                        .findFirstByAnalysisTypeAndSessionIdAndResultHashAndStatusInOrderByCreatedAtDesc(
                                req.analysisType(), req.sessionId(), resultHash, REUSABLE_STATUSES);

                if (existingOpt.isPresent()) {
                    WookAnalysisVideoExportEntity existing = existingOpt.get();
                    if (WookAnalysisVideoExportEntity.STATUS_READY.equals(existing.getStatus())) {
                        Path existingFile = existing.getOutputFilePath() == null
                                ? null
                                : Path.of(existing.getOutputFilePath());
                        boolean stillValid = existingFile != null
                                && Files.isRegularFile(existingFile)
                                && (existing.getExpiresAt() == null || existing.getExpiresAt().isAfter(nowSeoul()));
                        if (stillValid) {
                            return new ExportAcceptedResponse(existing.getExportId(), existing.getStatus());
                        }
                        markExpiredAndDeleteFile(existing.getExportId(), existingFile);
                    } else {
                        return new ExportAcceptedResponse(existing.getExportId(), existing.getStatus());
                    }
                }

                synchronized (diskLock) {
                    cleanupExpiredExportsLocked();
                    if (trackedDiskBytes.get() >= maxDiskBytes) {
                        reclaimDiskSpaceLocked(maxDiskBytes - 1L, null);
                    }
                    if (trackedDiskBytes.get() >= maxDiskBytes) {
                        throw new ResponseStatusException(
                                HttpStatus.INSUFFICIENT_STORAGE,
                                "분석 영상 보관 공간 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.");
                    }
                }

                String exportId = UUID.randomUUID().toString();
                String downloadFilename = buildDownloadFilename(req.analysisType(), req.sessionId());
                LocalDateTime now = nowSeoul();

                transactionTemplate.executeWithoutResult(tx -> exportRepository.saveAndFlush(
                        WookAnalysisVideoExportEntity.builder()
                                .exportId(exportId)
                                .analysisType(req.analysisType())
                                .sessionId(req.sessionId())
                                .adminId(req.adminId())
                                .branchId(req.branchId())
                                .resultHash(resultHash)
                                .status(WookAnalysisVideoExportEntity.STATUS_QUEUED)
                                .progress(0)
                                .downloadFilename(downloadFilename)
                                .createdAt(now)
                                .updatedAt(now)
                                .build()));

                try {
                    renderExecutor.execute(() -> runRenderJob(exportId, req));
                    leaseTransferred = true;
                } catch (RejectedExecutionException queueFull) {
                    transactionTemplate.executeWithoutResult(tx -> exportRepository.deleteById(exportId));
                    throw new ResponseStatusException(
                            HttpStatus.TOO_MANY_REQUESTS,
                            "분석 영상 생성 대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요.");
                }

                return new ExportAcceptedResponse(exportId, WookAnalysisVideoExportEntity.STATUS_QUEUED);
            }
        } catch (IOException ioError) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "분석 영상 생성 입력 파일을 읽지 못했습니다.");
        } finally {
            if (!leaseTransferred) {
                releaseQuietly(req.sourceLease());
            }
        }
    }

    public ExportStatusResponse getExportStatus(
            String analysisType,
            String sessionId,
            String exportId,
            String basePath,
            Long authorizedAdminId,
            Long authorizedBranchId) {
        WookAnalysisVideoExportEntity entity = requireOwnedExport(
                analysisType, sessionId, exportId, authorizedAdminId, authorizedBranchId);

        String status = entity.getStatus();
        if (WookAnalysisVideoExportEntity.STATUS_READY.equals(status)) {
            Path file = entity.getOutputFilePath() == null ? null : Path.of(entity.getOutputFilePath());
            boolean expired = (entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(nowSeoul()))
                    || file == null
                    || !Files.isRegularFile(file);
            if (expired) {
                markExpiredAndDeleteFile(exportId, file);
                status = WookAnalysisVideoExportEntity.STATUS_EXPIRED;
            }
        }

        String downloadUrl = WookAnalysisVideoExportEntity.STATUS_READY.equals(status)
                ? basePath + "/sessions/" + sessionId + "/exports/" + exportId + "/download"
                : null;
        ExportErrorInfo error = WookAnalysisVideoExportEntity.STATUS_FAILED.equals(status)
                ? new ExportErrorInfo(
                        entity.getErrorCode() != null ? entity.getErrorCode() : "EXPORT_FAILED",
                        entity.getErrorMessage() != null ? entity.getErrorMessage() : "분석 영상 생성에 실패했습니다.")
                : null;

        return new ExportStatusResponse(
                entity.getExportId(),
                status,
                entity.getProgress(),
                downloadUrl,
                error);
    }

    /**
     * 완성된 READY 상태의 MP4 파일만 attachment로 스트리밍 다운로드한다.
     * 진행 중·실패·만료 파일은 제공하지 않으며, 입차/출차/정산 DB는 일절 변경하지 않는다.
     */
    public void downloadExport(
            String analysisType,
            String sessionId,
            String exportId,
            Long authorizedAdminId,
            Long authorizedBranchId,
            HttpServletResponse response) {
        requireOwnedExport(
                analysisType, sessionId, exportId, authorizedAdminId, authorizedBranchId);

        AtomicInteger counter = activeDownloaders.computeIfAbsent(exportId, ignored -> new AtomicInteger(0));
        counter.incrementAndGet();
        try {
            WookAnalysisVideoExportEntity current = exportRepository
                    .findByExportIdAndAnalysisTypeAndSessionId(exportId, analysisType, sessionId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "분석 영상 생성 작업을 찾을 수 없습니다."));

            String status = current.getStatus();
            if (WookAnalysisVideoExportEntity.STATUS_QUEUED.equals(status)
                    || WookAnalysisVideoExportEntity.STATUS_RENDERING.equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "분석 영상이 아직 생성 중입니다.");
            }
            if (WookAnalysisVideoExportEntity.STATUS_FAILED.equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "생성에 실패한 분석 영상은 다운로드할 수 없습니다.");
            }
            if (WookAnalysisVideoExportEntity.STATUS_EXPIRED.equals(status)) {
                throw new ResponseStatusException(HttpStatus.GONE, "분석 영상 보관 기간이 만료되었습니다.");
            }

            Path file = current.getOutputFilePath() == null ? null : Path.of(current.getOutputFilePath());
            if ((current.getExpiresAt() != null && !current.getExpiresAt().isAfter(nowSeoul()))
                    || file == null
                    || !Files.isRegularFile(file)) {
                markExpiredAndDeleteFile(exportId, file);
                throw new ResponseStatusException(HttpStatus.GONE, "분석 영상 보관 기간이 만료되었습니다.");
            }

            long fileLength;
            try {
                fileLength = Files.size(file);
            } catch (IOException e) {
                throw new ResponseStatusException(HttpStatus.GONE, "분석 영상 파일을 읽을 수 없습니다.");
            }
            if (fileLength <= 0L) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "완성된 분석 영상 파일이 비어 있습니다.");
            }

            String filename = (current.getDownloadFilename() == null || current.getDownloadFilename().isBlank())
                    ? buildDownloadFilename(analysisType, sessionId)
                    : current.getDownloadFilename();

            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("video/mp4");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentLengthLong(fileLength);

            streamFile(file, fileLength, response);
        } finally {
            if (counter.decrementAndGet() <= 0) {
                activeDownloaders.remove(exportId, counter);
            }
        }
    }

    /**
     * 원본 세션 만료 시 해당 세션의 보관 영상도 EXPIRED로 전환하고 파일을 정리한다.
     */
    public void expireSessionExports(String analysisType, String sessionId) {
        if (analysisType == null || sessionId == null) {
            return;
        }
        try {
            List<WookAnalysisVideoExportEntity> readyList = exportRepository
                    .findAllByAnalysisTypeAndSessionIdAndStatusIn(
                            analysisType, sessionId, List.of(WookAnalysisVideoExportEntity.STATUS_READY));
            if (readyList == null) {
                return;
            }
            for (WookAnalysisVideoExportEntity entity : readyList) {
                if (hasActiveDownloaders(entity.getExportId())) {
                    continue;
                }
                Path file = entity.getOutputFilePath() == null ? null : Path.of(entity.getOutputFilePath());
                markExpiredAndDeleteFile(entity.getExportId(), file);
            }
        } catch (RuntimeException ignored) {
        }
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown.set(true);
        cleanupExecutor.shutdownNow();
        for (RenderHandle handle : activeRenderHandles.values()) {
            handle.abort();
        }
        activeRenderHandles.clear();
        renderExecutor.shutdownNow();
    }

    // --- Internal Render Worker ---

    private void runRenderJob(String exportId, ExportSourceRequest req) {
        RenderHandle handle = new RenderHandle();
        activeRenderHandles.put(exportId, handle);
        Path partFile = exportDirectory.resolve(exportId + ".mp4.part");
        Path finalFile = exportDirectory.resolve(exportId + ".mp4");
        try {
            if (shuttingDown.get()) {
                failExport(exportId, "SERVER_SHUTTING_DOWN", "서버 종료로 분석 영상 생성이 중단되었습니다.");
                return;
            }
            if (!Files.isRegularFile(req.videoFile()) || !Files.isRegularFile(req.timelineFile())) {
                failExport(exportId, "SOURCE_EXPIRED", "원본 영상 또는 타임라인 파일이 만료되어 생성할 수 없습니다.");
                return;
            }

            Files.createDirectories(exportDirectory);
            updateProgress(exportId, WookAnalysisVideoExportEntity.STATUS_RENDERING, 15);

            AtomicInteger lastReportedProgress = new AtomicInteger(15);
            RenderOutcome outcome = exportClient.renderToFile(
                    req.videoFile(),
                    req.videoFilename(),
                    req.videoMediaType(),
                    req.timelineFile(),
                    req.analysisType(),
                    partFile,
                    maxExportFileBytes,
                    handle,
                    bytesWritten -> {
                        int estimated = bytesWritten > 0L ? 75 : 25;
                        int prev = lastReportedProgress.get();
                        if (estimated > prev && lastReportedProgress.compareAndSet(prev, estimated)) {
                            updateProgress(exportId, WookAnalysisVideoExportEntity.STATUS_RENDERING, estimated);
                        }
                    });

            if (shuttingDown.get()) {
                deleteQuietly(partFile);
                failExport(exportId, "SERVER_SHUTTING_DOWN", "서버 종료로 분석 영상 생성이 중단되었습니다.");
                return;
            }
            if (!outcome.success()) {
                deleteQuietly(partFile);
                failExport(
                        exportId,
                        outcome.errorCode() != null ? outcome.errorCode() : "RENDER_FAILED",
                        outcome.errorMessage() != null ? outcome.errorMessage() : "분석 영상 생성에 실패했습니다.");
                return;
            }

            long outputBytes = outcome.bytesWritten();
            synchronized (diskLock) {
                long targetBeforeAdd = maxDiskBytes - outputBytes;
                if (trackedDiskBytes.get() > targetBeforeAdd) {
                    reclaimDiskSpaceLocked(targetBeforeAdd, exportId);
                }
                if (trackedDiskBytes.get() + outputBytes > maxDiskBytes) {
                    deleteQuietly(partFile);
                    failExport(exportId, "STORAGE_LIMIT_EXCEEDED", "분석 영상 디스크 보관 한도를 초과했습니다.");
                    return;
                }
            }

            moveAtomically(partFile, finalFile);

            LocalDateTime now = nowSeoul();
            LocalDateTime expiresAt = now.plus(retention);
            boolean committed = Boolean.TRUE.equals(transactionTemplate.execute(tx -> {
                WookAnalysisVideoExportEntity entity = exportRepository.findById(exportId).orElse(null);
                if (entity == null || !WookAnalysisVideoExportEntity.STATUS_RENDERING.equals(entity.getStatus())) {
                    return Boolean.FALSE;
                }
                entity.setStatus(WookAnalysisVideoExportEntity.STATUS_READY);
                entity.setProgress(100);
                entity.setOutputFilePath(finalFile.toAbsolutePath().toString());
                entity.setOutputSizeBytes(outputBytes);
                entity.setErrorCode(null);
                entity.setErrorMessage(null);
                entity.setCompletedAt(now);
                entity.setExpiresAt(expiresAt);
                entity.setUpdatedAt(now);
                exportRepository.saveAndFlush(entity);
                return Boolean.TRUE;
            }));

            if (committed) {
                trackedDiskBytes.addAndGet(outputBytes);
            } else {
                deleteQuietly(finalFile);
            }
        } catch (Throwable unexpected) {
            deleteQuietly(partFile);
            log.error("분석 영상 생성 처리 중 예기치 못한 오류: exportId={}", exportId, unexpected);
            failExport(exportId, "EXPORT_INTERNAL_ERROR", "분석 영상 생성 처리 중 내부 오류가 발생했습니다.");
        } finally {
            activeRenderHandles.remove(exportId, handle);
            deleteQuietly(partFile);
            releaseQuietly(req.sourceLease());
        }
    }

    private void updateProgress(String exportId, String status, int progress) {
        try {
            transactionTemplate.executeWithoutResult(tx ->
                    exportRepository.findById(exportId).ifPresent(entity -> {
                        if (IN_FLIGHT_STATUSES.contains(entity.getStatus())) {
                            entity.setStatus(status);
                            entity.setProgress(progress);
                            entity.setUpdatedAt(nowSeoul());
                            exportRepository.saveAndFlush(entity);
                        }
                    }));
        } catch (RuntimeException ignored) {
        }
    }

    private void failExport(String exportId, String code, String message) {
        try {
            transactionTemplate.executeWithoutResult(tx ->
                    exportRepository.findById(exportId).ifPresent(entity -> {
                        if (!WookAnalysisVideoExportEntity.STATUS_READY.equals(entity.getStatus())) {
                            entity.setStatus(WookAnalysisVideoExportEntity.STATUS_FAILED);
                            entity.setErrorCode(code);
                            entity.setErrorMessage(message);
                            entity.setOutputFilePath(null);
                            entity.setOutputSizeBytes(null);
                            entity.setUpdatedAt(nowSeoul());
                            exportRepository.saveAndFlush(entity);
                        }
                    }));
        } catch (RuntimeException ignored) {
        }
    }

    private WookAnalysisVideoExportEntity requireOwnedExport(
            String analysisType,
            String sessionId,
            String exportId,
            Long authorizedAdminId,
            Long authorizedBranchId) {
        if (exportId == null || exportId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "분석 영상 생성 작업을 찾을 수 없습니다.");
        }
        WookAnalysisVideoExportEntity entity = exportRepository
                .findByExportIdAndAnalysisTypeAndSessionId(exportId, analysisType, sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "분석 영상 생성 작업을 찾을 수 없습니다."));
        if (!entity.getAdminId().equals(authorizedAdminId) || !entity.getBranchId().equals(authorizedBranchId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인이 요청한 담당 지점의 분석 영상만 접근할 수 있습니다.");
        }
        return entity;
    }

    // --- Cleanup & Disk Quota Helpers ---

    private void cleanupExpiredExportsSafe() {
        try {
            synchronized (diskLock) {
                cleanupExpiredExportsLocked();
            }
        } catch (Throwable ignored) {
        }
    }

    private void cleanupExpiredExportsLocked() {
        LocalDateTime now = nowSeoul();
        List<WookAnalysisVideoExportEntity> expired = exportRepository
                .findByStatusAndExpiresAtLessThanEqualOrderByExpiresAtAsc(
                        WookAnalysisVideoExportEntity.STATUS_READY, now);
        if (expired == null) {
            return;
        }
        for (WookAnalysisVideoExportEntity entity : expired) {
            if (hasActiveDownloaders(entity.getExportId())) {
                continue;
            }
            Path file = entity.getOutputFilePath() == null ? null : Path.of(entity.getOutputFilePath());
            markExpiredAndDeleteFile(entity.getExportId(), file);
        }
    }

    private void reclaimDiskSpaceLocked(long targetBytes, String protectedExportId) {
        List<WookAnalysisVideoExportEntity> oldestReady = exportRepository
                .findByStatusOrderByCompletedAtAscCreatedAtAsc(WookAnalysisVideoExportEntity.STATUS_READY);
        if (oldestReady == null) {
            return;
        }
        for (WookAnalysisVideoExportEntity entity : oldestReady) {
            if (trackedDiskBytes.get() <= targetBytes) {
                break;
            }
            if (entity.getExportId().equals(protectedExportId) || hasActiveDownloaders(entity.getExportId())) {
                continue;
            }
            Path file = entity.getOutputFilePath() == null ? null : Path.of(entity.getOutputFilePath());
            markExpiredAndDeleteFile(entity.getExportId(), file);
        }
    }

    private void markExpiredAndDeleteFile(String exportId, Path file) {
        long freed = deleteAndMeasure(file);
        if (freed > 0L) {
            trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - freed));
        }
        try {
            transactionTemplate.executeWithoutResult(tx ->
                    exportRepository.findById(exportId).ifPresent(entity -> {
                        entity.setStatus(WookAnalysisVideoExportEntity.STATUS_EXPIRED);
                        entity.setOutputFilePath(null);
                        entity.setOutputSizeBytes(null);
                        entity.setUpdatedAt(nowSeoul());
                        exportRepository.saveAndFlush(entity);
                    }));
        } catch (RuntimeException ignored) {
        }
    }

    private void cleanupOrphanPartFiles() {
        if (!Files.isDirectory(exportDirectory)) {
            return;
        }
        try (var stream = Files.list(exportDirectory)) {
            for (Path p : stream.toList()) {
                if (p.getFileName().toString().endsWith(".mp4.part")) {
                    deleteQuietly(p);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private boolean hasActiveDownloaders(String exportId) {
        AtomicInteger counter = activeDownloaders.get(exportId);
        return counter != null && counter.get() > 0;
    }

    private static void streamFile(Path file, long length, HttpServletResponse response) {
        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(buffer);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            OutputStream out = response.getOutputStream();
            long remaining = length;
            while (remaining > 0L) {
                int toRead = (int) Math.min(buffer.length, remaining);
                bb.clear();
                bb.limit(toRead);
                int read = channel.read(bb);
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
        } catch (IOException ignored) {
        }
    }

    private static String computeResultHash(String analysisType, String sessionId, Path timelineFile) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((analysisType + "|" + sessionId + "|").getBytes(UTF_8));
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            try (InputStream in = Files.newInputStream(timelineFile)) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    md.update(buf, 0, read);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String buildDownloadFilename(String analysisType, String sessionId) {
        String safeSession = sessionId.replaceAll("[^a-zA-Z0-9_-]", "");
        if (safeSession.length() > 36) {
            safeSession = safeSession.substring(0, 36);
        }
        String prefix = WookAnalysisVideoExportEntity.TYPE_EXIT.equals(analysisType)
                ? "exit-analysis-"
                : "entry-analysis-";
        return prefix + safeSession + ".mp4";
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static long deleteAndMeasure(Path path) {
        if (path == null) {
            return 0L;
        }
        long size = 0L;
        try {
            if (Files.isRegularFile(path)) {
                size = Files.size(path);
            }
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
        return size;
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    private static void releaseQuietly(Runnable lease) {
        if (lease != null) {
            try {
                lease.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDateTime();
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger seq = new AtomicInteger(1);
        return runnable -> {
            Thread t = new Thread(runnable, prefix + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    public record ExportSourceRequest(
            String analysisType,
            String sessionId,
            Long adminId,
            Long branchId,
            Path videoFile,
            String videoFilename,
            MediaType videoMediaType,
            Path timelineFile,
            Runnable sourceLease) {
    }
}
