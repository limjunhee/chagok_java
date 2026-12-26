package com.example.chagok.nagagi.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.nagagi.NagagiException;
import com.example.chagok.nagagi.dto.NagagiDtos.NagagiErrorResponse;

import tools.jackson.databind.json.JsonMapper;

/**
 * 나가기 전용 독립 미디어 저장소.
 * - 요청 종료 전에 업로드 영상을 전용 관리 디렉터리로 복사해 background 작업이 MultipartFile에 의존하지 않게 한다.
 * - GET/HEAD 및 Range(206/416) 스트리밍을 지원하며 파일 전체를 메모리에 적재하지 않는다.
 */
@Service
public class NagagiMediaStorageService {

    private static final int STREAM_BUFFER_BYTES = 64 * 1024;

    private final JsonMapper jsonMapper;
    private final Path storageDirectory;
    private final long maxInputVideoBytes;
    private final long maxStorageDiskBytes;

    public NagagiMediaStorageService(
            JsonMapper jsonMapper,
            @Value("${app.nagagi.storage-dir:}") String storageDir,
            @Value("${app.nagagi.max-input-video-bytes:524288000}") long maxInputVideoBytes,
            @Value("${app.nagagi.max-storage-disk-bytes:2147483648}") long maxStorageDiskBytes) {
        this.jsonMapper = jsonMapper;
        Path sysTemp = Path.of(System.getProperty("java.io.tmpdir"));
        this.storageDirectory = (storageDir == null || storageDir.isBlank())
                ? sysTemp.resolve("chagok-nagagi-storage")
                : Path.of(storageDir.trim());
        this.maxInputVideoBytes = Math.max(1024L, maxInputVideoBytes);
        this.maxStorageDiskBytes = Math.max(this.maxInputVideoBytes, maxStorageDiskBytes);
    }

    public long getMaxStorageDiskBytes() {
        return maxStorageDiskBytes;
    }

    public StoredMediaFile saveUploadedVideo(String sessionId, MultipartFile file) throws IOException {
        Files.createDirectories(storageDirectory);
        String ext = extractSafeExtension(file.getOriginalFilename());
        Path target = storageDirectory.resolve(sessionId + "-nagagi" + ext);
        long bytes = copyMultipartToFile(file, target, maxInputVideoBytes);
        return new StoredMediaFile(target, bytes);
    }

    public void streamMedia(
            Path mediaFile,
            MediaType mediaType,
            String rangeHeader,
            boolean headOnly,
            HttpServletResponse response) {
        if (mediaFile == null || !Files.isRegularFile(mediaFile) || !Files.isReadable(mediaFile)) {
            throw NagagiException.notFound("MEDIA_NOT_FOUND", "보관된 출구 영상을 찾을 수 없습니다.");
        }
        long fileLength;
        try {
            fileLength = Files.size(mediaFile);
        } catch (IOException e) {
            throw NagagiException.notFound("MEDIA_NOT_FOUND", "출구 영상을 읽을 수 없습니다.");
        }
        if (fileLength <= 0L) {
            throw NagagiException.notFound("MEDIA_NOT_FOUND", "출구 영상 파일이 비어 있습니다.");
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
            writeRangeNotSatisfiable(fileLength, headOnly, response);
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

    public static long deleteAndMeasureFreedBytes(Path path) {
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
            return new ByteRange(start, Math.min(end, fileLength - 1L));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void writeRangeNotSatisfiable(long fileLength, boolean headOnly, HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + fileLength);
        if (headOnly) {
            return;
        }
        response.setContentType("application/json;charset=UTF-8");
        try {
            jsonMapper.writeValue(response.getWriter(),
                    new NagagiErrorResponse("INVALID_RANGE", "요청한 Range 범위가 영상 크기와 맞지 않습니다."));
        } catch (IOException ignored) {
        }
    }

    private static void streamFileRegion(
            Path file, long startOffset, long length, HttpServletResponse response) {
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
            // 클라이언트 seek 또는 연결 종료
        }
    }

    private static long copyMultipartToFile(MultipartFile file, Path target, long maxBytes) throws IOException {
        if (file.getSize() > maxBytes) {
            throw NagagiException.payloadTooLarge(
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
                    throw NagagiException.payloadTooLarge(
                            "VIDEO_FILE_TOO_LARGE",
                            "업로드 영상 크기가 허용 한도(" + maxBytes + " bytes)를 초과했습니다.");
                }
                out.write(buffer, 0, read);
            }
            out.flush();
            if (written <= 0L) {
                throw NagagiException.badRequest("INVALID_VIDEO_FILE", "비어 있는 영상 파일은 업로드할 수 없습니다.");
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

    public record StoredMediaFile(Path path, long sizeBytes) {
    }

    record ByteRange(long start, long end) {
    }
}
