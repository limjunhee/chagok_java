package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.TimelineEventRecord;
import com.example.chagok.config.error.ApiErrorResponse;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Service
public class WookLiveAnalysisStorageService {

    private static final int STREAM_BUFFER_BYTES = 64 * 1024;

    private final JsonMapper jsonMapper;
    private final ObjectWriter compactWriter;
    private final Path inputTempDirectory;
    private final Path storageDirectory;
    private final long maxInputVideoBytes;
    private final int maxTimelineFrames;
    private final int maxTimelineEvents;
    private final long maxTimelineFileBytes;
    private final long maxStorageDiskBytes;

    public WookLiveAnalysisStorageService(
            JsonMapper jsonMapper,
            @Value("${app.wook-live.temp-dir:}") String inputTempDir,
            @Value("${app.wook-live.storage-dir:}") String storageDir,
            @Value("${app.wook-live.max-input-video-bytes:524288000}") long maxInputVideoBytes,
            @Value("${app.wook-live.max-timeline-frames:60000}") int maxTimelineFrames,
            @Value("${app.wook-live.max-timeline-events:20000}") int maxTimelineEvents,
            @Value("${app.wook-live.max-timeline-file-bytes:134217728}") long maxTimelineFileBytes,
            @Value("${app.wook-live.max-storage-disk-bytes:2147483648}") long maxStorageDiskBytes) {
        this.jsonMapper = jsonMapper;
        this.compactWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        Path sysTemp = Path.of(System.getProperty("java.io.tmpdir"));
        this.inputTempDirectory = (inputTempDir == null || inputTempDir.isBlank())
                ? sysTemp.resolve("chagok-wook-live-analysis-input")
                : Path.of(inputTempDir.trim());
        this.storageDirectory = (storageDir == null || storageDir.isBlank())
                ? sysTemp.resolve("chagok-wook-live-analysis-storage")
                : Path.of(storageDir.trim());

        this.maxInputVideoBytes = Math.max(1024L, maxInputVideoBytes);
        this.maxTimelineFrames = Math.max(1, maxTimelineFrames);
        this.maxTimelineEvents = Math.max(1, maxTimelineEvents);
        this.maxTimelineFileBytes = Math.max(4096L, maxTimelineFileBytes);
        this.maxStorageDiskBytes = Math.max(this.maxTimelineFileBytes, maxStorageDiskBytes);
    }

    public long getMaxInputVideoBytes() {
        return maxInputVideoBytes;
    }

    public long getMaxStorageDiskBytes() {
        return maxStorageDiskBytes;
    }

    public StoredFile savePlateTempFile(String sessionId, MultipartFile file) throws IOException {
        Files.createDirectories(inputTempDirectory);
        String ext = extractSafeExtension(file.getOriginalFilename());
        // 사용자 파일명을 경로로 직접 사용하지 않고 세션 UUID 기반 경로만 사용한다.
        Path target = inputTempDirectory.resolve(sessionId + "-plate" + ext);
        long bytes = copyMultipartToFile(file, target, maxInputVideoBytes);
        return new StoredFile(target, bytes);
    }

    public StoredFile saveParkingMediaFile(String sessionId, MultipartFile file) throws IOException {
        Files.createDirectories(storageDirectory);
        String ext = extractSafeExtension(file.getOriginalFilename());
        // 원본 주차 영상은 재생용 스토리지에 독립 수명으로 보관한다.
        Path target = storageDirectory.resolve(sessionId + "-parking" + ext);
        long bytes = copyMultipartToFile(file, target, maxInputVideoBytes);
        return new StoredFile(target, bytes);
    }

    public TimelineWriter openTimelineWriter(String sessionId) throws IOException {
        Files.createDirectories(storageDirectory);
        Path framesPart = storageDirectory.resolve(sessionId + "-frames.ndjson.part");
        Path eventsPart = storageDirectory.resolve(sessionId + "-events.ndjson.part");
        Path timelinePart = storageDirectory.resolve(sessionId + "-timeline.json.part");
        Path timelineFinal = storageDirectory.resolve(sessionId + "-timeline.json");
        return new TimelineWriter(
                sessionId,
                framesPart,
                eventsPart,
                timelinePart,
                timelineFinal,
                jsonMapper,
                compactWriter,
                maxTimelineFrames,
                maxTimelineEvents,
                maxTimelineFileBytes);
    }

    public void streamParkingMedia(
            Path mediaFile,
            MediaType mediaType,
            String rangeHeader,
            boolean headOnly,
            String sessionId,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (mediaFile == null || !Files.isRegularFile(mediaFile)) {
            throw WookLiveAnalysisException.notFound(
                    "LIVE_MEDIA_NOT_FOUND", "보관된 주차 원본 영상을 찾을 수 없습니다.");
        }
        long fileLength;
        try {
            fileLength = Files.size(mediaFile);
        } catch (IOException e) {
            throw WookLiveAnalysisException.notFound(
                    "LIVE_MEDIA_NOT_FOUND", "주차 원본 영상을 읽을 수 없습니다.");
        }
        if (fileLength <= 0L) {
            throw WookLiveAnalysisException.notFound(
                    "LIVE_MEDIA_NOT_FOUND", "주차 원본 영상 파일이 비어 있습니다.");
        }

        String contentType = (mediaType == null || MediaType.APPLICATION_OCTET_STREAM.equals(mediaType))
                ? "video/mp4"
                : mediaType.toString();

        if (rangeHeader == null || rangeHeader.isBlank()) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(contentType);
            response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentLengthLong(fileLength);
            if (!headOnly) {
                streamFileRegion(mediaFile, 0L, fileLength, response);
            }
            return;
        }

        ByteRange range = parseSingleByteRange(rangeHeader, fileLength);
        if (range == null) {
            writeRangeNotSatisfiable(fileLength, sessionId, headOnly, request, response);
            return;
        }

        long contentLength = range.end() - range.start() + 1L;
        response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
        response.setContentType(contentType);
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader(HttpHeaders.CONTENT_RANGE,
                "bytes " + range.start() + "-" + range.end() + "/" + fileLength);
        response.setContentLengthLong(contentLength);
        if (!headOnly) {
            streamFileRegion(mediaFile, range.start(), contentLength, response);
        }
    }

    public void streamTimelineJson(Path timelineFile, HttpServletResponse response) {
        if (timelineFile == null || !Files.isRegularFile(timelineFile)) {
            throw WookLiveAnalysisException.notFound(
                    "LIVE_TIMELINE_NOT_FOUND", "완성된 타임라인 파일을 찾을 수 없습니다.");
        }
        long fileLength;
        try {
            fileLength = Files.size(timelineFile);
        } catch (IOException e) {
            throw WookLiveAnalysisException.notFound(
                    "LIVE_TIMELINE_NOT_FOUND", "타임라인 파일을 읽을 수 없습니다.");
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentLengthLong(fileLength);
        streamFileRegion(timelineFile, 0L, fileLength, response);
    }

    public static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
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
            Path file,
            long startOffset,
            long length,
            HttpServletResponse response) {
        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        ByteBuffer byteBuffer = ByteBuffer.wrap(buffer);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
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
            // 클라이언트 탐색(seek) 또는 연결 종료는 정상 흐름이다.
        }
    }

    private static long copyMultipartToFile(MultipartFile file, Path target, long maxBytes) throws IOException {
        if (file.getSize() > maxBytes) {
            throw WookLiveAnalysisException.payloadTooLarge(
                    "VIDEO_FILE_TOO_LARGE",
                    "업로드 영상 크기가 허용 한도(" + maxBytes + " bytes)를 초과했습니다.");
        }
        long written = 0L;
        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        boolean completed = false;
        try (InputStream in = file.getInputStream();
                OutputStream out = Files.newOutputStream(
                        target,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                written += read;
                if (written > maxBytes) {
                    throw WookLiveAnalysisException.payloadTooLarge(
                            "VIDEO_FILE_TOO_LARGE",
                            "업로드 영상 크기가 허용 한도(" + maxBytes + " bytes)를 초과했습니다.");
                }
                out.write(buffer, 0, read);
            }
            out.flush();
            if (written <= 0L) {
                throw WookLiveAnalysisException.badRequest(
                        "INVALID_VIDEO_FILES", "비어 있는 영상 파일은 업로드할 수 없습니다.");
            }
            completed = true;
            return written;
        } finally {
            if (!completed) {
                deleteQuietly(target);
            }
        }
    }

    private static String extractSafeExtension(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return ".mp4";
        }
        int dot = originalFilename.lastIndexOf('.');
        if (dot >= 0 && dot < originalFilename.length() - 1) {
            String ext = originalFilename.substring(dot).replaceAll("[^a-zA-Z0-9.]", "");
            if (ext.length() >= 2 && ext.length() <= 6 && ext.startsWith(".")) {
                return ext;
            }
        }
        return ".mp4";
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public record StoredFile(Path path, long sizeBytes) {
    }

    public record FinalizedTimeline(Path timelineFile, long timelineBytes, long parkingMediaBytes) {
    }

    record ByteRange(long start, long end) {
    }

    public static final class TimelineLimitExceededException extends RuntimeException {
        private final String code;

        TimelineLimitExceededException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    /**
     * Live 세션 전용 디스크 타임라인 작성기.
     * 프레임·이벤트를 분석 중 디스크 staging 파일에 순차 기록하고,
     * 분석 완료 후 pts_ms 순서를 보장하며 단일 timeline.json으로 원자적 게시한다.
     */
    public static final class TimelineWriter {
        private final String sessionId;
        private final Path framesPartFile;
        private final Path eventsPartFile;
        private final Path timelinePartFile;
        private final Path timelineFinalFile;
        private final JsonMapper jsonMapper;
        private final ObjectWriter compactWriter;
        private final int maxFrames;
        private final int maxEvents;
        private final long maxFileBytes;

        private final Object ioLock = new Object();
        private OutputStream framesOut;
        private OutputStream eventsOut;
        private int frameCount;
        private int eventCount;
        private long stagedBytes;
        private boolean framesSorted = true;
        private long lastFramePtsMs = Long.MIN_VALUE;
        private boolean closed;

        TimelineWriter(
                String sessionId,
                Path framesPartFile,
                Path eventsPartFile,
                Path timelinePartFile,
                Path timelineFinalFile,
                JsonMapper jsonMapper,
                ObjectWriter compactWriter,
                int maxFrames,
                int maxEvents,
                long maxFileBytes) throws IOException {
            this.sessionId = sessionId;
            this.framesPartFile = framesPartFile;
            this.eventsPartFile = eventsPartFile;
            this.timelinePartFile = timelinePartFile;
            this.timelineFinalFile = timelineFinalFile;
            this.jsonMapper = jsonMapper;
            this.compactWriter = compactWriter;
            this.maxFrames = maxFrames;
            this.maxEvents = maxEvents;
            this.maxFileBytes = maxFileBytes;
            this.framesOut = new BufferedOutputStream(Files.newOutputStream(
                    framesPartFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE), STREAM_BUFFER_BYTES);
            this.eventsOut = new BufferedOutputStream(Files.newOutputStream(
                    eventsPartFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE), STREAM_BUFFER_BYTES);
        }

        public void appendFrame(long ptsMs, JsonNode frameData) throws IOException {
            synchronized (ioLock) {
                if (closed) {
                    return;
                }
                if (frameCount >= maxFrames) {
                    throw new TimelineLimitExceededException(
                            "TIMELINE_FRAME_LIMIT_EXCEEDED",
                            "타임라인 프레임 보관 한도(" + maxFrames + ")를 초과했습니다.");
                }
                byte[] json = serializeBytes(frameData);
                long projected = stagedBytes + json.length + 1L;
                if (projected > maxFileBytes) {
                    throw new TimelineLimitExceededException(
                            "TIMELINE_SIZE_LIMIT_EXCEEDED",
                            "타임라인 디스크 허용 크기(" + maxFileBytes + " bytes)를 초과했습니다.");
                }
                if (ptsMs < lastFramePtsMs) {
                    framesSorted = false;
                } else {
                    lastFramePtsMs = ptsMs;
                }
                framesOut.write(json);
                framesOut.write('\n');
                frameCount++;
                stagedBytes = projected;
            }
        }

        public void appendEvent(long eventSeq, String type, Long videoTimeMs, Object data) throws IOException {
            synchronized (ioLock) {
                if (closed) {
                    return;
                }
                if (eventCount >= maxEvents) {
                    throw new TimelineLimitExceededException(
                            "TIMELINE_EVENT_LIMIT_EXCEEDED",
                            "타임라인 이벤트 보관 한도(" + maxEvents + ")를 초과했습니다.");
                }
                TimelineEventRecord record = new TimelineEventRecord(eventSeq, type, videoTimeMs, data);
                byte[] json = serializeBytes(record);
                long projected = stagedBytes + json.length + 1L;
                if (projected > maxFileBytes) {
                    throw new TimelineLimitExceededException(
                            "TIMELINE_SIZE_LIMIT_EXCEEDED",
                            "타임라인 디스크 허용 크기(" + maxFileBytes + " bytes)를 초과했습니다.");
                }
                eventsOut.write(json);
                eventsOut.write('\n');
                eventCount++;
                stagedBytes = projected;
            }
        }

        public FinalizedTimeline finalizeAtomically(
                long durationMs,
                Object layoutObject,
                Path parkingMediaFile) throws IOException {
            synchronized (ioLock) {
                closeWritersLocked();
            }

            if (parkingMediaFile == null || !Files.isRegularFile(parkingMediaFile) || !Files.isReadable(parkingMediaFile)) {
                throw new IOException("재생용 주차 원본 미디어 파일에 접근할 수 없습니다.");
            }
            long mediaBytes = Files.size(parkingMediaFile);
            if (mediaBytes <= 0L) {
                throw new IOException("재생용 주차 원본 미디어 파일이 비어 있습니다.");
            }

            boolean published = false;
            try {
                long writtenBytes = writeCombinedTimelinePart(durationMs, layoutObject);
                if (writtenBytes > maxFileBytes) {
                    throw new TimelineLimitExceededException(
                            "TIMELINE_SIZE_LIMIT_EXCEEDED",
                            "최종 타임라인 크기(" + writtenBytes + " bytes)가 허용 한도(" + maxFileBytes + " bytes)를 초과했습니다.");
                }
                moveAtomically(timelinePartFile, timelineFinalFile);
                published = true;
                return new FinalizedTimeline(timelineFinalFile, writtenBytes, mediaBytes);
            } finally {
                deleteQuietly(framesPartFile);
                deleteQuietly(eventsPartFile);
                if (!published) {
                    deleteQuietly(timelinePartFile);
                }
            }
        }

        public Path getFinalTimelinePath() {
            return timelineFinalFile;
        }

        public void closeAndCleanupStaging() {
            synchronized (ioLock) {
                closeWritersLocked();
            }
            deleteQuietly(framesPartFile);
            deleteQuietly(eventsPartFile);
            deleteQuietly(timelinePartFile);
        }

        private long writeCombinedTimelinePart(long durationMs, Object layoutObject) throws IOException {
            CountingOutputStream counting = new CountingOutputStream(new BufferedOutputStream(
                    Files.newOutputStream(
                            timelinePartFile,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE),
                    STREAM_BUFFER_BYTES), maxFileBytes);
            try (counting) {
                counting.write(("{\"session_id\":" + compactWriter.writeValueAsString(sessionId)).getBytes(UTF_8));
                counting.write((",\"duration_ms\":" + durationMs).getBytes(UTF_8));
                counting.write(",\"layout\":".getBytes(UTF_8));
                counting.write(serializeBytes(layoutObject));
                counting.write(",\"frames\":[".getBytes(UTF_8));
                if (framesSorted) {
                    copyNdjsonAsJsonArray(framesPartFile, counting);
                } else {
                    copySortedFramesAsJsonArray(framesPartFile, counting);
                }
                counting.write("],\"events\":[".getBytes(UTF_8));
                copyNdjsonAsJsonArray(eventsPartFile, counting);
                counting.write("]}".getBytes(UTF_8));
                counting.flush();
                return counting.bytesWritten;
            }
        }

        private void copyNdjsonAsJsonArray(Path ndjsonFile, OutputStream out) throws IOException {
            if (!Files.isRegularFile(ndjsonFile) || Files.size(ndjsonFile) == 0L) {
                return;
            }
            boolean first = true;
            try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(ndjsonFile), STREAM_BUFFER_BYTES)) {
                ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(512);
                int b;
                while ((b = in.read()) != -1) {
                    if (b == '\n') {
                        if (lineBuf.size() > 0) {
                            if (!first) {
                                out.write(',');
                            }
                            lineBuf.writeTo(out);
                            lineBuf.reset();
                            first = false;
                        }
                    } else if (b != '\r') {
                        lineBuf.write(b);
                    }
                }
                if (lineBuf.size() > 0) {
                    if (!first) {
                        out.write(',');
                    }
                    lineBuf.writeTo(out);
                }
            }
        }

        private void copySortedFramesAsJsonArray(Path ndjsonFile, OutputStream out) throws IOException {
            if (!Files.isRegularFile(ndjsonFile) || Files.size(ndjsonFile) == 0L) {
                return;
            }
            List<FrameSlice> slices = new ArrayList<>(frameCount);
            try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(ndjsonFile), STREAM_BUFFER_BYTES)) {
                ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(512);
                long offset = 0L;
                long lineStart = 0L;
                int index = 0;
                int b;
                while ((b = in.read()) != -1) {
                    if (b == '\n') {
                        int len = lineBuf.size();
                        if (len > 0) {
                            long pts = extractPtsMs(lineBuf.toByteArray());
                            slices.add(new FrameSlice(pts, index++, lineStart, len));
                            lineBuf.reset();
                        }
                        offset++;
                        lineStart = offset;
                    } else {
                        if (b != '\r') {
                            lineBuf.write(b);
                        }
                        offset++;
                    }
                }
                if (lineBuf.size() > 0) {
                    long pts = extractPtsMs(lineBuf.toByteArray());
                    slices.add(new FrameSlice(pts, index, lineStart, lineBuf.size()));
                }
            }

            slices.sort(Comparator.comparingLong(FrameSlice::ptsMs)
                    .thenComparingInt(FrameSlice::arrivalIndex));

            byte[] copyBuf = new byte[STREAM_BUFFER_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(copyBuf);
            try (FileChannel channel = FileChannel.open(ndjsonFile, StandardOpenOption.READ)) {
                boolean first = true;
                for (FrameSlice slice : slices) {
                    if (!first) {
                        out.write(',');
                    }
                    channel.position(slice.fileOffset());
                    int remaining = slice.byteLength();
                    while (remaining > 0) {
                        int toRead = Math.min(copyBuf.length, remaining);
                        bb.clear();
                        bb.limit(toRead);
                        int read = channel.read(bb);
                        if (read < 0) {
                            break;
                        }
                        out.write(copyBuf, 0, read);
                        remaining -= read;
                    }
                    first = false;
                }
            }
        }

        private long extractPtsMs(byte[] lineBytes) {
            try {
                JsonNode node = jsonMapper.readTree(lineBytes);
                JsonNode pts = node.path("pts_ms");
                return pts.isNumber() ? Math.round(pts.asDouble()) : 0L;
            } catch (JacksonException e) {
                return 0L;
            }
        }

        private byte[] serializeBytes(Object value) throws IOException {
            try {
                return compactWriter.writeValueAsBytes(value);
            } catch (JacksonException e) {
                throw new IOException("타임라인 JSON 직렬화 오류", e);
            }
        }

        private void closeWritersLocked() {
            closed = true;
            if (framesOut != null) {
                try {
                    framesOut.flush();
                    framesOut.close();
                } catch (IOException ignored) {
                }
                framesOut = null;
            }
            if (eventsOut != null) {
                try {
                    eventsOut.flush();
                    eventsOut.close();
                } catch (IOException ignored) {
                }
                eventsOut = null;
            }
        }

        private record FrameSlice(long ptsMs, int arrivalIndex, long fileOffset, int byteLength) {
        }

        private static final class CountingOutputStream extends OutputStream {
            private final OutputStream delegate;
            private final long maxBytes;
            long bytesWritten;

            CountingOutputStream(OutputStream delegate, long maxBytes) {
                this.delegate = delegate;
                this.maxBytes = maxBytes;
            }

            @Override
            public void write(int b) throws IOException {
                checkLimit(1L);
                delegate.write(b);
                bytesWritten++;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                checkLimit(len);
                delegate.write(b, off, len);
                bytesWritten += len;
            }

            @Override
            public void flush() throws IOException {
                delegate.flush();
            }

            @Override
            public void close() throws IOException {
                delegate.close();
            }

            private void checkLimit(long add) {
                if (bytesWritten + add > maxBytes) {
                    throw new TimelineLimitExceededException(
                            "TIMELINE_SIZE_LIMIT_EXCEEDED",
                            "최종 타임라인 크기가 허용 한도(" + maxBytes + " bytes)를 초과했습니다.");
                }
            }
        }
    }
}
