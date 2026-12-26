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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportAcceptedResponse;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportErrorInfo;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportStatusResponse;
import com.example.chagok.admin.service.WookAnalysisVideoExportClient.RenderHandle;
import com.example.chagok.admin.service.WookAnalysisVideoExportClient.RenderOutcome;

/**
 * 실시간 입차·출차 분석 영상(MP4) 생성·다운로드 서비스 (인메모리 + 임시 디렉터리).
 * - DB 테이블 없이 서버 메모리와 임시 디렉터리로 작업 상태·재사용·만료를 관리한다.
 */
@Service
@Slf4j
public class WookAnalysisVideoExportService {

    public static final String TYPE_ENTRY = "entry";
    public static final String TYPE_EXIT = "exit";

    public static final String STATUS_QUEUED = "QUEUED";
    public static final String STATUS_RENDERING = "RENDERING";
    public static final String STATUS_READY = "READY";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    private static final int STREAM_BUFFER_BYTES = 64 * 1024;

    private final WookAnalysisVideoExportClient exportClient;
    private final Clock clock;

    private final Path exportDirectory;
    private final long maxExportFileBytes;
    private final long maxDiskBytes;
    private final Duration retention;

    private final ThreadPoolExecutor renderExecutor;
    private final ScheduledExecutorService cleanupExecutor;

    private final ConcurrentHashMap<String, ExportJob> jobsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> exportIdByHashKey = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> sessionLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RenderHandle> activeRenderHandles = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> activeDownloaders = new ConcurrentHashMap<>();
    private final Object diskLock = new Object();
    private final AtomicLong trackedDiskBytes = new AtomicLong(0L);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public WookAnalysisVideoExportService(
            WookAnalysisVideoExportClient exportClient,
            Clock clock,
            @Value("${app.wook-export.storage-dir:}") String storageDir,
            @Value("${app.wook-export.max-concurrency:1}") int maxConcurrency,
            @Value("${app.wook-export.max-queue-size:10}") int maxQueueSize,
            @Value("${app.wook-export.max-export-file-bytes:1073741824}") long maxExportFileBytes,
            @Value("${app.wook-export.max-disk-bytes:4294967296}") long maxDiskBytes,
            @Value("${app.wook-export.retention:PT1H}") String retention,
            @Value("${app.wook-export.cleanup-interval:PT1M}") String cleanupInterval) {
        this.exportClient = exportClient;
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

            String resultHash = computeResultHash(req.analysisType(), req.sessionId(), req.timelineFile());
            String hashKey = req.analysisType() + ":" + req.sessionId() + ":" + resultHash;
            Object lock = sessionLocks.computeIfAbsent(req.analysisType() + ":" + req.sessionId(), ignored -> new Object());

            synchronized (lock) {
                String existingId = exportIdByHashKey.get(hashKey);
                if (existingId != null) {
                    ExportJob existing = jobsById.get(existingId);
                    if (existing != null) {
                        synchronized (existing.lock) {
                            if (STATUS_READY.equals(existing.status)) {
                                boolean stillValid = existing.outputFile != null
                                        && Files.isRegularFile(existing.outputFile)
                                        && (existing.expiresAt == null || existing.expiresAt.isAfter(nowSeoul()));
                                if (stillValid) {
                                    return new ExportAcceptedResponse(existing.exportId, existing.status);
                                }
                                expireJobLocked(existing);
                            } else if (STATUS_QUEUED.equals(existing.status) || STATUS_RENDERING.equals(existing.status)) {
                                return new ExportAcceptedResponse(existing.exportId, existing.status);
                            }
                        }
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
                ExportJob job = new ExportJob(
                        exportId,
                        req.analysisType(),
                        req.sessionId(),
                        req.adminId(),
                        req.branchId(),
                        buildDownloadFilename(req.analysisType(), req.sessionId()),
                        nowSeoul());
                jobsById.put(exportId, job);
                exportIdByHashKey.put(hashKey, exportId);

                try {
                    renderExecutor.execute(() -> runRenderJob(job, req));
                    leaseTransferred = true;
                } catch (RejectedExecutionException queueFull) {
                    jobsById.remove(exportId, job);
                    exportIdByHashKey.remove(hashKey, exportId);
                    throw new ResponseStatusException(
                            HttpStatus.TOO_MANY_REQUESTS,
                            "분석 영상 생성 대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요.");
                }

                return new ExportAcceptedResponse(exportId, STATUS_QUEUED);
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
        ExportJob job = requireOwnedExport(analysisType, sessionId, exportId, authorizedAdminId, authorizedBranchId);

        synchronized (job.lock) {
            if (STATUS_READY.equals(job.status)) {
                boolean expired = (job.expiresAt != null && !job.expiresAt.isAfter(nowSeoul()))
                        || job.outputFile == null
                        || !Files.isRegularFile(job.outputFile);
                if (expired) {
                    expireJobLocked(job);
                }
            }

            String downloadUrl = STATUS_READY.equals(job.status)
                    ? basePath + "/sessions/" + sessionId + "/exports/" + exportId + "/download"
                    : null;
            ExportErrorInfo error = STATUS_FAILED.equals(job.status)
                    ? new ExportErrorInfo(
                            job.errorCode != null ? job.errorCode : "EXPORT_FAILED",
                            job.errorMessage != null ? job.errorMessage : "분석 영상 생성에 실패했습니다.")
                    : null;

            return new ExportStatusResponse(job.exportId, job.status, job.progress, downloadUrl, error);
        }
    }

    public void downloadExport(
            String analysisType,
            String sessionId,
            String exportId,
            Long authorizedAdminId,
            Long authorizedBranchId,
            HttpServletResponse response) {
        ExportJob job = requireOwnedExport(analysisType, sessionId, exportId, authorizedAdminId, authorizedBranchId);

        AtomicInteger counter = activeDownloaders.computeIfAbsent(exportId, ignored -> new AtomicInteger(0));
        counter.incrementAndGet();
        try {
            Path file;
            String filename;
            synchronized (job.lock) {
                if (STATUS_QUEUED.equals(job.status) || STATUS_RENDERING.equals(job.status)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "분석 영상이 아직 생성 중입니다.");
                }
                if (STATUS_FAILED.equals(job.status)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "생성에 실패한 분석 영상은 다운로드할 수 없습니다.");
                }
                if (STATUS_EXPIRED.equals(job.status)) {
                    throw new ResponseStatusException(HttpStatus.GONE, "분석 영상 보관 기간이 만료되었습니다.");
                }
                if ((job.expiresAt != null && !job.expiresAt.isAfter(nowSeoul()))
                        || job.outputFile == null
                        || !Files.isRegularFile(job.outputFile)) {
                    expireJobLocked(job);
                    throw new ResponseStatusException(HttpStatus.GONE, "분석 영상 보관 기간이 만료되었습니다.");
                }
                file = job.outputFile;
                filename = job.downloadFilename;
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

    public void expireSessionExports(String analysisType, String sessionId) {
        if (analysisType == null || sessionId == null) {
            return;
        }
        for (ExportJob job : jobsById.values()) {
            if (analysisType.equals(job.analysisType) && sessionId.equals(job.sessionId)) {
                if (hasActiveDownloaders(job.exportId)) {
                    continue;
                }
                synchronized (job.lock) {
                    if (STATUS_READY.equals(job.status)) {
                        expireJobLocked(job);
                    }
                }
            }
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
        for (ExportJob job : jobsById.values()) {
            synchronized (job.lock) {
                deleteQuietly(job.outputFile);
            }
        }
        jobsById.clear();
        exportIdByHashKey.clear();
        renderExecutor.shutdownNow();
    }

    private void runRenderJob(ExportJob job, ExportSourceRequest req) {
        RenderHandle handle = new RenderHandle();
        activeRenderHandles.put(job.exportId, handle);
        Path partFile = exportDirectory.resolve(job.exportId + ".mp4.part");
        Path finalFile = exportDirectory.resolve(job.exportId + ".mp4");
        try {
            if (shuttingDown.get()) {
                failJob(job, "SERVER_SHUTTING_DOWN", "서버 종료로 분석 영상 생성이 중단되었습니다.");
                return;
            }
            if (!Files.isRegularFile(req.videoFile()) || !Files.isRegularFile(req.timelineFile())) {
                failJob(job, "SOURCE_EXPIRED", "원본 영상 또는 타임라인 파일이 만료되어 생성할 수 없습니다.");
                return;
            }

            Files.createDirectories(exportDirectory);
            synchronized (job.lock) {
                job.status = STATUS_RENDERING;
                job.progress = 15;
            }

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
                            synchronized (job.lock) {
                                if (STATUS_RENDERING.equals(job.status)) {
                                    job.progress = estimated;
                                }
                            }
                        }
                    });

            if (shuttingDown.get()) {
                deleteQuietly(partFile);
                failJob(job, "SERVER_SHUTTING_DOWN", "서버 종료로 분석 영상 생성이 중단되었습니다.");
                return;
            }
            if (!outcome.success()) {
                deleteQuietly(partFile);
                failJob(
                        job,
                        outcome.errorCode() != null ? outcome.errorCode() : "RENDER_FAILED",
                        outcome.errorMessage() != null ? outcome.errorMessage() : "분석 영상 생성에 실패했습니다.");
                return;
            }

            long outputBytes = outcome.bytesWritten();
            synchronized (diskLock) {
                long targetBeforeAdd = maxDiskBytes - outputBytes;
                if (trackedDiskBytes.get() > targetBeforeAdd) {
                    reclaimDiskSpaceLocked(targetBeforeAdd, job.exportId);
                }
                if (trackedDiskBytes.get() + outputBytes > maxDiskBytes) {
                    deleteQuietly(partFile);
                    failJob(job, "STORAGE_LIMIT_EXCEEDED", "분석 영상 디스크 보관 한도를 초과했습니다.");
                    return;
                }
            }

            moveAtomically(partFile, finalFile);
            LocalDateTime now = nowSeoul();
            synchronized (job.lock) {
                job.status = STATUS_READY;
                job.progress = 100;
                job.outputFile = finalFile;
                job.completedAt = now;
                job.expiresAt = now.plus(retention);
            }
            trackedDiskBytes.addAndGet(outputBytes);
        } catch (Throwable unexpected) {
            deleteQuietly(partFile);
            log.error("분석 영상 생성 처리 중 오류 exportId={}", job.exportId, unexpected);
            failJob(job, "EXPORT_INTERNAL_ERROR", "분석 영상 생성 처리 중 내부 오류가 발생했습니다.");
        } finally {
            activeRenderHandles.remove(job.exportId, handle);
            deleteQuietly(partFile);
            releaseQuietly(req.sourceLease());
        }
    }

    private void failJob(ExportJob job, String code, String message) {
        synchronized (job.lock) {
            if (!STATUS_READY.equals(job.status)) {
                job.status = STATUS_FAILED;
                job.errorCode = code;
                job.errorMessage = message;
            }
        }
    }

    private void expireJobLocked(ExportJob job) {
        long freed = deleteAndMeasure(job.outputFile);
        if (freed > 0L) {
            trackedDiskBytes.updateAndGet(cur -> Math.max(0L, cur - freed));
        }
        job.outputFile = null;
        job.status = STATUS_EXPIRED;
    }

    private ExportJob requireOwnedExport(
            String analysisType,
            String sessionId,
            String exportId,
            Long authorizedAdminId,
            Long authorizedBranchId) {
        if (exportId == null || exportId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "분석 영상 생성 작업을 찾을 수 없습니다.");
        }
        ExportJob job = jobsById.get(exportId);
        if (job == null || !analysisType.equals(job.analysisType) || !sessionId.equals(job.sessionId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "분석 영상 생성 작업을 찾을 수 없습니다.");
        }
        if (!job.adminId.equals(authorizedAdminId) || !job.branchId.equals(authorizedBranchId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인이 요청한 담당 지점의 분석 영상만 접근할 수 있습니다.");
        }
        return job;
    }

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
        for (ExportJob job : jobsById.values()) {
            if (hasActiveDownloaders(job.exportId)) {
                continue;
            }
            synchronized (job.lock) {
                if (STATUS_READY.equals(job.status) && job.expiresAt != null && !job.expiresAt.isAfter(now)) {
                    expireJobLocked(job);
                }
            }
        }
    }

    private void reclaimDiskSpaceLocked(long targetBytes, String protectedExportId) {
        List<ExportJob> readyJobs = new ArrayList<>();
        for (ExportJob job : jobsById.values()) {
            if (job.exportId.equals(protectedExportId) || hasActiveDownloaders(job.exportId)) {
                continue;
            }
            synchronized (job.lock) {
                if (STATUS_READY.equals(job.status)) {
                    readyJobs.add(job);
                }
            }
        }
        readyJobs.sort(Comparator.comparing(j -> j.completedAt != null ? j.completedAt : j.createdAt));
        for (ExportJob job : readyJobs) {
            if (trackedDiskBytes.get() <= targetBytes) {
                break;
            }
            synchronized (job.lock) {
                if (STATUS_READY.equals(job.status)) {
                    expireJobLocked(job);
                }
            }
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
        String prefix = TYPE_EXIT.equals(analysisType) ? "exit-analysis-" : "entry-analysis-";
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

    private static final class ExportJob {
        final String exportId;
        final String analysisType;
        final String sessionId;
        final Long adminId;
        final Long branchId;
        final String downloadFilename;
        final LocalDateTime createdAt;

        final Object lock = new Object();
        String status = STATUS_QUEUED;
        int progress = 0;
        Path outputFile;
        String errorCode;
        String errorMessage;
        LocalDateTime completedAt;
        LocalDateTime expiresAt;

        ExportJob(
                String exportId,
                String analysisType,
                String sessionId,
                Long adminId,
                Long branchId,
                String downloadFilename,
                LocalDateTime createdAt) {
            this.exportId = exportId;
            this.analysisType = analysisType;
            this.sessionId = sessionId;
            this.adminId = adminId;
            this.branchId = branchId;
            this.downloadFilename = downloadFilename;
            this.createdAt = createdAt;
        }
    }
}
