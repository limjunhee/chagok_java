package com.example.chagok.nagagi.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.time.Duration;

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
import org.springframework.stereotype.Component;
import org.springframework.web.util.DefaultUriBuilderFactory;

import com.example.chagok.nagagi.dto.NagagiDtos;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * Python 나가기 출구 번호판 OCR 스트리밍 클라이언트.
 * POST /nagagi/v1/plate/stream (multipart: file, sessionId -> application/x-ndjson)
 */
@Component
public class NagagiPythonClient {

    public static final String PLATE_STREAM_PATH = "/nagagi/v1/plate/stream";

    private static final int MIN_LINE_BYTES = 1024;
    private static final int ERROR_SNIPPET_BYTES = 512;

    private final DefaultUriBuilderFactory uriFactory;
    private final ConnectionConfig connectionConfig;
    private final RequestConfig requestConfig;
    private final JsonMapper jsonMapper;
    private final ObjectReader eventReader;
    private final int maxLineBytes;

    public NagagiPythonClient(
            @Value("${app.nagagi.python-base-url:${app.plate-api.base-url}}") String baseUrl,
            @Value("${app.nagagi.connect-timeout:PT3S}") String connectTimeout,
            @Value("${app.nagagi.read-timeout:PT30M}") String readTimeout,
            @Value("${app.nagagi.max-line-bytes:1048576}") int maxLineBytes,
            JsonMapper jsonMapper) {
        this.uriFactory = new DefaultUriBuilderFactory(baseUrl);
        Duration connect = Duration.parse(connectTimeout);
        Duration read = Duration.parse(readTimeout);
        this.connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(connect))
                .setSocketTimeout(Timeout.of(read))
                .build();
        this.requestConfig = RequestConfig.custom()
                .setAuthenticationEnabled(false)
                .setResponseTimeout(Timeout.of(read))
                .build();
        this.jsonMapper = jsonMapper;
        this.eventReader = jsonMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.maxLineBytes = Math.max(MIN_LINE_BYTES, maxLineBytes);
    }

    public StreamOutcome streamPlateOcr(
            String sessionId,
            Path videoFile,
            String filename,
            MediaType mediaType,
            StreamHandle handle,
            EventCallback callback) {
        if (handle.isAborted()) {
            return StreamOutcome.canceled();
        }

        CloseableHttpClient client = openStreamingClient();
        URI targetUri = uriFactory.builder().path(PLATE_STREAM_PATH).build();
        HttpPost request = new HttpPost(targetUri);
        if (!handle.attachRequest(client, request)) {
            request.cancel();
            client.close(CloseMode.IMMEDIATE);
            return StreamOutcome.canceled();
        }

        CloseableHttpResponse response = null;
        try {
            request.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_NDJSON_VALUE);
            request.setHeader(HttpHeaders.CONNECTION, "close");

            MultipartEntityBuilder multipart = MultipartEntityBuilder.create().setCharset(UTF_8);
            multipart.addPart("file", new FileBody(
                    videoFile.toFile(),
                    parseContentType(mediaType),
                    filename));
            multipart.addTextBody("sessionId", sessionId, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            request.setEntity(multipart.build());

            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            if (!handle.attachResponse(response)) {
                response.close(CloseMode.IMMEDIATE);
                return StreamOutcome.canceled();
            }

            int status = response.getCode();
            var contentTypeHeader = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            String contentType = contentTypeHeader == null ? null : contentTypeHeader.getValue();
            var entity = response.getEntity();
            InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();

            if (status != HttpStatus.OK.value()) {
                String snippet = readShortBody(body);
                return StreamOutcome.failed(
                        "UPSTREAM_HTTP_" + status,
                        "Python 번호판 OCR 요청 실패 (HTTP " + status + ")"
                                + (snippet.isBlank() ? "" : ": " + snippet));
            }
            if (!isNdjson(contentType)) {
                return StreamOutcome.failed(
                        "INVALID_CONTENT_TYPE",
                        "Python 번호판 OCR 응답 형식이 application/x-ndjson이 아닙니다.");
            }

            return readLines(sessionId, body, handle, callback);
        } catch (LineTooLongException e) {
            if (handle.isAborted()) {
                return StreamOutcome.canceled();
            }
            return StreamOutcome.failed("NDJSON_LINE_TOO_LONG", e.getMessage());
        } catch (IllegalArgumentException invalidEvent) {
            if (handle.isAborted()) {
                return StreamOutcome.canceled();
            }
            return StreamOutcome.failed("INVALID_EVENT", invalidEvent.getMessage());
        } catch (IOException exception) {
            if (handle.isAborted()) {
                return StreamOutcome.canceled();
            }
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
            boolean isTimeout = cause instanceof SocketTimeoutException;
            return StreamOutcome.failed(
                    isTimeout ? "UPSTREAM_TIMEOUT" : "UPSTREAM_IO_ERROR",
                    isTimeout
                            ? "Python 번호판 OCR 서버 응답 시간이 초과되었습니다."
                            : "Python 번호판 OCR 서버와 통신 중 오류가 발생했습니다.");
        } finally {
            handle.clear(client, request, response);
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            client.close(CloseMode.IMMEDIATE);
        }
    }

    private StreamOutcome readLines(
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

            PythonPlateEvent parsed = parseEvent(expectedSessionId, rawLine);
            StreamDecision decision = callback.onEvent(parsed);
            if (decision == StreamDecision.COMPLETED) {
                return StreamOutcome.completed();
            }
            if (decision == StreamDecision.HANDLED_FAILURE) {
                return StreamOutcome.handledFailure();
            }
            if (decision == StreamDecision.CANCELED) {
                return StreamOutcome.canceled();
            }
        }

        if (handle.isAborted()) {
            return StreamOutcome.canceled();
        }
        return StreamOutcome.failed(
                "UNEXPECTED_EOF",
                "Python 번호판 OCR 스트림이 completed 이벤트 없이 종료되었습니다.");
    }

    private PythonPlateEvent parseEvent(String expectedSessionId, String rawLine) {
        JsonNode root;
        try {
            root = eventReader.readTree(rawLine);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Python OCR NDJSON 파싱 오류: " + e.getMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Python OCR 이벤트가 JSON 객체가 아닙니다.");
        }

        JsonNode versionNode = root.path("schemaVersion");
        if (!versionNode.isIntegralNumber() || versionNode.asInt() != NagagiDtos.SCHEMA_VERSION) {
            throw new IllegalArgumentException("지원하지 않는 Python OCR schemaVersion입니다.");
        }

        String sessionId = root.path("sessionId").asString("");
        if (!expectedSessionId.equals(sessionId)) {
            throw new IllegalArgumentException("Python OCR 이벤트의 sessionId가 일치하지 않습니다.");
        }

        JsonNode seqNode = root.path("seq");
        if (!seqNode.isIntegralNumber() || seqNode.asLong() < 0) {
            throw new IllegalArgumentException("Python OCR 이벤트의 seq가 0 이상의 정수가 아닙니다.");
        }
        long seq = seqNode.asLong();

        String type = root.path("type").asString("").trim();
        if (type.isBlank()) {
            throw new IllegalArgumentException("Python OCR 이벤트의 type이 비어 있습니다.");
        }

        JsonNode data = root.path("data");
        if (data.isMissingNode() || data.isNull()) {
            data = jsonMapper.createObjectNode();
        } else if (!data.isObject()) {
            throw new IllegalArgumentException("Python OCR 이벤트의 data가 JSON 객체가 아닙니다.");
        }

        return new PythonPlateEvent(sessionId, seq, type, data);
    }

    private CloseableHttpClient openStreamingClient() {
        BasicHttpClientConnectionManager cm = new BasicHttpClientConnectionManager();
        cm.setConnectionConfig(connectionConfig);
        return HttpClients.custom()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(requestConfig)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableContentCompression()
                .build();
    }

    private static ContentType parseContentType(MediaType mediaType) {
        if (mediaType == null) {
            return ContentType.parse("video/mp4");
        }
        try {
            return ContentType.parse(mediaType.toString());
        } catch (Exception e) {
            return ContentType.parse("video/mp4");
        }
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
                            "Python OCR NDJSON 단일 라인 길이가 허용 한도(" + maxLineBytes + " bytes)를 초과했습니다.");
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
            throw new IllegalArgumentException("Python OCR NDJSON UTF-8 디코딩 오류", e);
        }
    }

    private static String readShortBody(InputStream body) {
        try {
            byte[] buf = body.readNBytes(ERROR_SNIPPET_BYTES);
            return new String(buf, UTF_8)
                    .replaceAll("https?://\\S+", "[internal-service]")
                    .replaceAll("\\s+", " ")
                    .trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static final class LineTooLongException extends RuntimeException {
        LineTooLongException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    public interface EventCallback {
        StreamDecision onEvent(PythonPlateEvent event);
    }

    public enum StreamDecision {
        CONTINUE,
        COMPLETED,
        HANDLED_FAILURE,
        CANCELED
    }

    public enum OutcomeStatus {
        COMPLETED,
        FAILED,
        HANDLED_FAILURE,
        CANCELED
    }

    public record StreamOutcome(OutcomeStatus status, String errorCode, String errorMessage) {
        public static StreamOutcome completed() {
            return new StreamOutcome(OutcomeStatus.COMPLETED, null, null);
        }

        public static StreamOutcome failed(String errorCode, String errorMessage) {
            return new StreamOutcome(OutcomeStatus.FAILED, errorCode, errorMessage);
        }

        public static StreamOutcome handledFailure() {
            return new StreamOutcome(OutcomeStatus.HANDLED_FAILURE, null, null);
        }

        public static StreamOutcome canceled() {
            return new StreamOutcome(OutcomeStatus.CANCELED, null, null);
        }
    }

    public record PythonPlateEvent(
            String sessionId,
            long seq,
            String type,
            JsonNode data) {
    }

    public static final class StreamHandle {
        private final Object lock = new Object();
        private boolean aborted;
        private CloseableHttpClient client;
        private HttpPost request;
        private CloseableHttpResponse response;

        public boolean isAborted() {
            synchronized (lock) {
                return aborted;
            }
        }

        boolean attachRequest(CloseableHttpClient client, HttpPost request) {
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

        void clear(CloseableHttpClient client, HttpPost request, CloseableHttpResponse response) {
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
            HttpPost req;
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
