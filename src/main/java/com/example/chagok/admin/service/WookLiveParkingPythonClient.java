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
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.regex.Pattern;

import org.apache.hc.client5.http.classic.methods.HttpDelete;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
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
import org.springframework.stereotype.Component;
import org.springframework.web.util.DefaultUriBuilderFactory;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
@Slf4j
public class WookLiveParkingPythonClient {

    public static final String ANALYZE_PATH = "/wook-live-parking/v1/analyze";
    public static final String RESULT_VIDEO_PATH = "/wook-live-parking/v1/results/{resultId}/video";
    public static final String RESULT_DELETE_PATH = "/wook-live-parking/v1/results/{resultId}";

    private static final Pattern VALID_RESULT_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final MediaType VIDEO_MP4 = MediaType.parseMediaType("video/mp4");
    private static final int MIN_LINE_BYTES = 1024;
    private static final int ERROR_SNIPPET_BYTES = 512;
    private static final int STREAM_BUFFER_BYTES = 64 * 1024;
    private static final int MIN_MP4_HEADER_BYTES = 12;

    private final DefaultUriBuilderFactory uriFactory;
    private final ConnectionConfig analyzeConnectionConfig;
    private final RequestConfig analyzeRequestConfig;
    private final ConnectionConfig deleteConnectionConfig;
    private final RequestConfig deleteRequestConfig;
    private final JsonMapper jsonMapper;
    private final ObjectReader eventReader;
    private final int maxLineBytes;

    public WookLiveParkingPythonClient(
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.wook-live-parking.connect-timeout:PT3S}") String connectTimeout,
            @Value("${app.wook-live-parking.read-timeout:${app.wook-v2.read-timeout:${app.vehicle-match-api.read-timeout:PT45M}}}") String readTimeout,
            @Value("${app.wook-live-parking.delete-timeout:PT5S}") String deleteTimeout,
            @Value("${app.wook-live-parking.max-line-bytes:1048576}") int maxLineBytes,
            JsonMapper jsonMapper) {
        this.uriFactory = new DefaultUriBuilderFactory(baseUrl);
        Duration connect = Duration.parse(connectTimeout);
        Duration read = Duration.parse(readTimeout);
        Duration delete = Duration.parse(deleteTimeout);

        this.analyzeConnectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(connect))
                .setSocketTimeout(Timeout.of(read))
                .build();
        this.analyzeRequestConfig = RequestConfig.custom()
                .setAuthenticationEnabled(false)
                .setResponseTimeout(Timeout.of(read))
                .build();

        this.deleteConnectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(connect))
                .setSocketTimeout(Timeout.of(delete))
                .build();
        this.deleteRequestConfig = RequestConfig.custom()
                .setAuthenticationEnabled(false)
                .setResponseTimeout(Timeout.of(delete))
                .build();

        this.jsonMapper = jsonMapper;
        this.eventReader = jsonMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.maxLineBytes = Math.max(MIN_LINE_BYTES, maxLineBytes);
    }

    public static boolean isValidResultId(String resultId) {
        if (resultId == null || resultId.isBlank()) {
            return false;
        }
        String trimmed = resultId.trim();
        if (!VALID_RESULT_ID.matcher(trimmed).matches()) {
            return false;
        }
        return !".".equals(trimmed) && !"..".equals(trimmed) && !trimmed.contains("..");
    }

    public AnalyzeOutcome analyze(
            String sessionId,
            Path plateTempFile,
            String plateFilename,
            MediaType plateMediaType,
            Path parkingTempFile,
            String parkingFilename,
            MediaType parkingMediaType,
            String parkingContextJson,
            StreamHandle handle,
            EventCallback callback) {
        if (handle.isAborted()) {
            return AnalyzeOutcome.canceled();
        }

        CloseableHttpClient client = openClient(analyzeConnectionConfig, analyzeRequestConfig);
        URI uri = uriFactory.builder().path(ANALYZE_PATH).build();
        HttpPost request = new HttpPost(uri);
        if (!handle.attachRequest(client, request)) {
            request.cancel();
            client.close(CloseMode.IMMEDIATE);
            return AnalyzeOutcome.canceled();
        }

        CloseableHttpResponse response = null;
        try {
            request.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_NDJSON_VALUE);
            request.setHeader(HttpHeaders.CONNECTION, "close");

            MultipartEntityBuilder multipart = MultipartEntityBuilder.create().setCharset(UTF_8);
            multipart.addTextBody("session_id", sessionId, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            multipart.addPart("plate_video", new FileBody(
                    plateTempFile.toFile(),
                    ContentType.parse(plateMediaType.toString()),
                    plateFilename));
            multipart.addPart("parking_video", new FileBody(
                    parkingTempFile.toFile(),
                    ContentType.parse(parkingMediaType.toString()),
                    parkingFilename));
            multipart.addTextBody(
                    "parking_context",
                    parkingContextJson,
                    ContentType.APPLICATION_JSON.withCharset(UTF_8));
            request.setEntity(multipart.build());

            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            if (!handle.attachResponse(response)) {
                response.close(CloseMode.IMMEDIATE);
                return AnalyzeOutcome.canceled();
            }

            int status = response.getCode();
            var contentTypeHeader = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            String contentType = contentTypeHeader == null ? null : contentTypeHeader.getValue();
            var entity = response.getEntity();
            InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();

            if (status != HttpStatus.OK.value()) {
                String snippet = readShortBody(body);
                return AnalyzeOutcome.failed(
                        "UPSTREAM_HTTP_" + status,
                        "Python 실시간 주차분석 요청 실패 (HTTP " + status + ")"
                                + (snippet.isBlank() ? "" : ": " + snippet));
            }
            if (!isNdjson(contentType)) {
                return AnalyzeOutcome.failed(
                        "INVALID_CONTENT_TYPE",
                        "Python 실시간 주차분석 응답 형식이 application/x-ndjson이 아닙니다: " + contentType);
            }

            return readProgressLines(sessionId, body, handle, callback);
        } catch (LineTooLongException e) {
            if (handle.isAborted()) {
                return AnalyzeOutcome.canceled();
            }
            return AnalyzeOutcome.failed("NDJSON_LINE_TOO_LONG", e.getMessage());
        } catch (IllegalArgumentException invalidEvent) {
            if (handle.isAborted()) {
                return AnalyzeOutcome.canceled();
            }
            return AnalyzeOutcome.failed("INVALID_EVENT", invalidEvent.getMessage());
        } catch (IOException exception) {
            if (handle.isAborted()) {
                return AnalyzeOutcome.canceled();
            }
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
            boolean isTimeout = cause instanceof SocketTimeoutException;
            return AnalyzeOutcome.failed(
                    isTimeout ? "UPSTREAM_TIMEOUT" : "UPSTREAM_IO_ERROR",
                    isTimeout
                            ? "Python 실시간 주차분석 서버 응답 시간이 초과됐습니다."
                            : "Python 실시간 주차분석 서버와 통신 중 오류가 발생했습니다: " + cause.getMessage());
        } finally {
            handle.clear(client, request, response);
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            client.close(CloseMode.IMMEDIATE);
        }
    }

    public DownloadOutcome downloadResultVideo(
            String resultId,
            Path targetPartFile,
            long maxResultFileBytes,
            StreamHandle handle) {
        if (!isValidResultId(resultId)) {
            return DownloadOutcome.failed("INVALID_RESULT_ID", "Python이 반환한 result_id 형식이 올바르지 않습니다.");
        }
        if (handle.isAborted()) {
            return DownloadOutcome.canceled();
        }

        String safeResultId = resultId.trim();
        CloseableHttpClient client = openClient(analyzeConnectionConfig, analyzeRequestConfig);
        URI uri = uriFactory.builder().path(RESULT_VIDEO_PATH).build(safeResultId);
        HttpGet request = new HttpGet(uri);
        if (!handle.attachRequest(client, request)) {
            request.cancel();
            client.close(CloseMode.IMMEDIATE);
            return DownloadOutcome.canceled();
        }

        CloseableHttpResponse response = null;
        boolean completedOk = false;
        try {
            request.setHeader(HttpHeaders.ACCEPT, VIDEO_MP4.toString());
            request.setHeader(HttpHeaders.CONNECTION, "close");

            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            if (!handle.attachResponse(response)) {
                response.close(CloseMode.IMMEDIATE);
                return DownloadOutcome.canceled();
            }

            int status = response.getCode();
            var contentTypeHeader = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            String contentType = contentTypeHeader == null ? null : contentTypeHeader.getValue();
            var entity = response.getEntity();
            InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();

            if (status != HttpStatus.OK.value()) {
                String snippet = readShortBody(body);
                return DownloadOutcome.failed(
                        "RESULT_DOWNLOAD_HTTP_" + status,
                        "Python 결과 영상 다운로드 실패 (HTTP " + status + ")"
                                + (snippet.isBlank() ? "" : ": " + snippet));
            }
            if (!isMp4ContentType(contentType)) {
                return DownloadOutcome.failed(
                        "INVALID_VIDEO_CONTENT_TYPE",
                        "Python 결과 영상 Content-Type이 video/mp4가 아닙니다: " + contentType);
            }

            long expectedLength = parseOptionalContentLength(response.getFirstHeader(HttpHeaders.CONTENT_LENGTH));
            if (expectedLength == 0L) {
                return DownloadOutcome.failed("EMPTY_RESULT_VIDEO", "Python 결과 영상 파일이 비어 있습니다.");
            }
            if (expectedLength > maxResultFileBytes) {
                return DownloadOutcome.failed(
                        "RESULT_VIDEO_TOO_LARGE",
                        "결과 영상 크기가 허용 한도(" + maxResultFileBytes + " bytes)를 초과했습니다.");
            }

            long totalWritten = 0L;
            byte[] buffer = new byte[STREAM_BUFFER_BYTES];
            try (OutputStream out = Files.newOutputStream(
                    targetPartFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                int read;
                while (!handle.isAborted() && (read = body.read(buffer)) != -1) {
                    totalWritten += read;
                    if (totalWritten > maxResultFileBytes) {
                        return DownloadOutcome.failed(
                                "RESULT_VIDEO_TOO_LARGE",
                                "결과 영상 크기가 허용 한도(" + maxResultFileBytes + " bytes)를 초과했습니다.");
                    }
                    out.write(buffer, 0, read);
                }
                out.flush();
            }

            if (handle.isAborted()) {
                return DownloadOutcome.canceled();
            }
            if (totalWritten <= 0L) {
                return DownloadOutcome.failed("EMPTY_RESULT_VIDEO", "다운로드된 결과 영상 파일이 비어 있습니다.");
            }
            if (expectedLength > 0L && totalWritten != expectedLength) {
                return DownloadOutcome.failed(
                        "INCOMPLETE_VIDEO_DOWNLOAD",
                        "결과 영상 다운로드가 중간에 중단되었습니다(expected=" + expectedLength
                                + ", actual=" + totalWritten + ").");
            }
            if (!isValidMp4File(targetPartFile, totalWritten)) {
                return DownloadOutcome.failed(
                        "INVALID_RESULT_VIDEO",
                        "다운로드된 결과 파일이 정상적인 MP4 영상 형식이 아닙니다.");
            }

            completedOk = true;
            return DownloadOutcome.success(totalWritten);
        } catch (IOException exception) {
            if (handle.isAborted()) {
                return DownloadOutcome.canceled();
            }
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
            boolean isTimeout = cause instanceof SocketTimeoutException;
            return DownloadOutcome.failed(
                    isTimeout ? "RESULT_DOWNLOAD_TIMEOUT" : "RESULT_DOWNLOAD_IO_ERROR",
                    isTimeout
                            ? "Python 결과 영상 다운로드 시간이 초과됐습니다."
                            : "Python 결과 영상 다운로드 중 오류가 발생했습니다: " + cause.getMessage());
        } finally {
            handle.clear(client, request, response);
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            client.close(CloseMode.IMMEDIATE);
            if (!completedOk) {
                deleteQuietly(targetPartFile);
            }
        }
    }

    /**
     * Spring이 결과 파일을 확보한 뒤 Python 측 결과 파일 정리를 요청한다.
     * 이미 정리된 파일(404/410)도 정상으로 간주하며, 정리 실패 시 예외를 던지지 않고 로그만 남긴다.
     */
    public boolean deleteResultBestEffort(String resultId) {
        if (!isValidResultId(resultId)) {
            return false;
        }
        String safeResultId = resultId.trim();
        CloseableHttpClient client = openClient(deleteConnectionConfig, deleteRequestConfig);
        URI uri = uriFactory.builder().path(RESULT_DELETE_PATH).build(safeResultId);
        HttpDelete request = new HttpDelete(uri);
        request.setHeader(HttpHeaders.CONNECTION, "close");

        CloseableHttpResponse response = null;
        try {
            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            int status = response.getCode();
            if (status == HttpStatus.OK.value()
                    || status == HttpStatus.ACCEPTED.value()
                    || status == HttpStatus.NO_CONTENT.value()
                    || status == HttpStatus.NOT_FOUND.value()
                    || status == HttpStatus.GONE.value()) {
                return true;
            }
            log.warn("Python 결과 파일 정리 응답 이상(보관 기간 정리 대상): resultId={}, status={}", safeResultId, status);
            return false;
        } catch (IOException e) {
            log.warn("Python 결과 파일 정리 요청 실패(보관 기간 정리 대상): resultId={}, error={}",
                    safeResultId, NestedExceptionUtils.getMostSpecificCause(e).getMessage());
            return false;
        } finally {
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            client.close(CloseMode.IMMEDIATE);
        }
    }

    private AnalyzeOutcome readProgressLines(
            String expectedSessionId,
            InputStream body,
            StreamHandle handle,
            EventCallback callback) throws IOException {
        BufferedInputStream input = new BufferedInputStream(body);
        while (!handle.isAborted()) {
            String rawLine = readLineUtf8(input, maxLineBytes);
            if (rawLine == null) {
                break;
            }
            if (rawLine.isBlank()) {
                continue;
            }
            PythonEvent event = parseEvent(expectedSessionId, rawLine);
            StreamDecision decision = callback.onEvent(event);
            if (decision == StreamDecision.READY) {
                return AnalyzeOutcome.ready();
            }
            if (decision == StreamDecision.HANDLED_FAILURE) {
                return AnalyzeOutcome.handledFailure();
            }
            if (decision == StreamDecision.CANCELED) {
                return AnalyzeOutcome.canceled();
            }
        }

        if (handle.isAborted()) {
            return AnalyzeOutcome.canceled();
        }
        return AnalyzeOutcome.failed(
                "UNEXPECTED_EOF",
                "Python 실시간 주차분석 스트림이 ready 이벤트 없이 종료되었습니다.");
    }

    private PythonEvent parseEvent(String expectedSessionId, String rawLine) {
        JsonNode root;
        try {
            root = eventReader.readTree(rawLine);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Python 실시간 주차분석 NDJSON 파싱 오류: " + e.getMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Python 실시간 주차분석 이벤트가 JSON 객체가 아닙니다.");
        }
        String sessionId = root.path("session_id").asString("");
        if (!expectedSessionId.equals(sessionId)) {
            throw new IllegalArgumentException("Python 이벤트의 session_id가 일치하지 않습니다.");
        }
        JsonNode seqNode = root.path("seq");
        if (!seqNode.isIntegralNumber() || seqNode.asLong() < 0) {
            throw new IllegalArgumentException("Python 이벤트의 seq가 0 이상의 정수가 아닙니다.");
        }
        long seq = seqNode.asLong();

        String type = root.path("type").asString("").trim();
        if (type.isBlank()) {
            throw new IllegalArgumentException("Python 이벤트의 type이 비어 있습니다.");
        }

        JsonNode data = root.path("data");
        if (data.isMissingNode() || data.isNull()) {
            data = jsonMapper.createObjectNode();
        } else if (!data.isObject()) {
            throw new IllegalArgumentException("Python 이벤트의 data가 JSON 객체가 아닙니다.");
        }

        return new PythonEvent(sessionId, seq, type, data);
    }

    private CloseableHttpClient openClient(ConnectionConfig connConfig, RequestConfig reqConfig) {
        BasicHttpClientConnectionManager connectionManager = new BasicHttpClientConnectionManager();
        connectionManager.setConnectionConfig(connConfig);
        return HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(reqConfig)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableContentCompression()
                .build();
    }

    private static boolean isNdjson(String header) {
        if (header == null || header.isBlank()) {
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

    private static boolean isMp4ContentType(String header) {
        if (header == null || header.isBlank()) {
            return false;
        }
        try {
            MediaType contentType = MediaType.parseMediaType(header);
            return VIDEO_MP4.equalsTypeAndSubtype(contentType);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static long parseOptionalContentLength(org.apache.hc.core5.http.Header header) {
        if (header == null || header.getValue() == null || header.getValue().isBlank()) {
            return -1L;
        }
        try {
            long value = Long.parseLong(header.getValue().trim());
            return value >= 0L ? value : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    static boolean isValidMp4File(Path file, long fileSize) {
        if (fileSize < MIN_MP4_HEADER_BYTES) {
            return false;
        }
        byte[] header = new byte[MIN_MP4_HEADER_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            int offset = 0;
            while (offset < header.length) {
                int read = in.read(header, offset, header.length - offset);
                if (read < 0) {
                    return false;
                }
                offset += read;
            }
        } catch (IOException e) {
            return false;
        }
        long boxSize = ((long) (header[0] & 0xFF) << 24)
                | ((long) (header[1] & 0xFF) << 16)
                | ((long) (header[2] & 0xFF) << 8)
                | (header[3] & 0xFF);
        boolean hasFtyp = header[4] == 'f' && header[5] == 't' && header[6] == 'y' && header[7] == 'p';
        if (!hasFtyp) {
            return false;
        }
        return boxSize == 1L || (boxSize >= 8L && boxSize <= fileSize);
    }

    private static String readLineUtf8(InputStream input, int maxLineBytes) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(256);
        int b;
        boolean sawAny = false;
        while ((b = input.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                if (line.size() >= maxLineBytes) {
                    throw new LineTooLongException(
                            "Python NDJSON 단일 라인 길이가 허용 한도(" + maxLineBytes + " bytes)를 초과했습니다.");
                }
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
            byte[] buf = body.readNBytes(ERROR_SNIPPET_BYTES);
            return new String(buf, UTF_8).replaceAll("\\s+", " ").trim();
        } catch (IOException e) {
            return "";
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

    private static final class LineTooLongException extends RuntimeException {
        LineTooLongException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    public interface EventCallback {
        StreamDecision onEvent(PythonEvent event);
    }

    public enum StreamDecision {
        CONTINUE,
        READY,
        HANDLED_FAILURE,
        CANCELED
    }

    public enum AnalyzeStatus {
        READY,
        FAILED,
        HANDLED_FAILURE,
        CANCELED
    }

    public record AnalyzeOutcome(AnalyzeStatus status, String errorCode, String errorMessage) {
        public static AnalyzeOutcome ready() {
            return new AnalyzeOutcome(AnalyzeStatus.READY, null, null);
        }

        public static AnalyzeOutcome failed(String errorCode, String errorMessage) {
            return new AnalyzeOutcome(AnalyzeStatus.FAILED, errorCode, errorMessage);
        }

        public static AnalyzeOutcome handledFailure() {
            return new AnalyzeOutcome(AnalyzeStatus.HANDLED_FAILURE, null, null);
        }

        public static AnalyzeOutcome canceled() {
            return new AnalyzeOutcome(AnalyzeStatus.CANCELED, null, null);
        }
    }

    public enum DownloadStatus {
        SUCCESS,
        FAILED,
        CANCELED
    }

    public record DownloadOutcome(DownloadStatus status, long bytesWritten, String errorCode, String errorMessage) {
        public static DownloadOutcome success(long bytesWritten) {
            return new DownloadOutcome(DownloadStatus.SUCCESS, bytesWritten, null, null);
        }

        public static DownloadOutcome failed(String errorCode, String errorMessage) {
            return new DownloadOutcome(DownloadStatus.FAILED, 0L, errorCode, errorMessage);
        }

        public static DownloadOutcome canceled() {
            return new DownloadOutcome(DownloadStatus.CANCELED, 0L, null, null);
        }
    }

    public record PythonEvent(
            String sessionId,
            long seq,
            String type,
            JsonNode data) {
    }

    public static final class StreamHandle {
        private final Object lock = new Object();
        private boolean aborted;
        private CloseableHttpClient client;
        private HttpUriRequestBase request;
        private CloseableHttpResponse response;

        public boolean isAborted() {
            synchronized (lock) {
                return aborted;
            }
        }

        boolean attachRequest(CloseableHttpClient client, HttpUriRequestBase request) {
            synchronized (lock) {
                if (aborted) {
                    return false;
                }
                this.client = client;
                this.request = request;
                return true;
            }
        }

        boolean attachResponse(CloseableHttpResponse response) {
            synchronized (lock) {
                if (aborted) {
                    return false;
                }
                this.response = response;
                return true;
            }
        }

        void clear(CloseableHttpClient client, HttpUriRequestBase request, CloseableHttpResponse response) {
            synchronized (lock) {
                if (this.response == response) {
                    this.response = null;
                }
                if (this.request == request) {
                    this.request = null;
                }
                if (this.client == client) {
                    this.client = null;
                }
            }
        }

        public void abort() {
            HttpUriRequestBase req;
            CloseableHttpResponse resp;
            CloseableHttpClient cli;
            synchronized (lock) {
                aborted = true;
                req = this.request;
                resp = this.response;
                cli = this.client;
                this.request = null;
                this.response = null;
                this.client = null;
            }
            if (req != null) {
                req.cancel();
            }
            if (resp != null) {
                resp.close(CloseMode.IMMEDIATE);
            }
            if (cli != null) {
                cli.close(CloseMode.IMMEDIATE);
            }
        }
    }
}
