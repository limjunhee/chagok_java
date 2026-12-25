package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;
import java.util.function.LongConsumer;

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

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WookAnalysisVideoExportClient {

    public static final String RENDER_PATH = "/analysis-video-export/v1/render";

    private static final int STREAM_BUFFER_BYTES = 64 * 1024;
    private static final int MAX_ERROR_BODY_BYTES = 8 * 1024;

    private final DefaultUriBuilderFactory uriFactory;
    private final ConnectionConfig connectionConfig;
    private final RequestConfig requestConfig;
    private final JsonMapper jsonMapper;

    public WookAnalysisVideoExportClient(
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.wook-export.connect-timeout:PT5S}") String connectTimeout,
            @Value("${app.wook-export.read-timeout:PT15M}") String readTimeout,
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
    }

    public RenderOutcome renderToFile(
            Path videoFile,
            String videoFilename,
            MediaType videoMediaType,
            Path timelineFile,
            String analysisType,
            Path partOutputFile,
            long maxOutputFileBytes,
            RenderHandle handle,
            LongConsumer bytesProgressCallback) {
        if (handle.isAborted()) {
            return RenderOutcome.failed("RENDER_ABORTED", "영상 생성 작업이 중단되었습니다.");
        }

        CloseableHttpClient client = openClient();
        URI targetUri = uriFactory.builder().path(RENDER_PATH).build();
        HttpPost request = new HttpPost(targetUri);
        if (!handle.attachRequest(client, request)) {
            request.cancel();
            client.close(CloseMode.IMMEDIATE);
            return RenderOutcome.failed("RENDER_ABORTED", "영상 생성 작업이 중단되었습니다.");
        }

        CloseableHttpResponse response = null;
        boolean succeeded = false;
        try {
            request.setHeader(HttpHeaders.ACCEPT, "video/mp4, application/json");
            request.setHeader(HttpHeaders.CONNECTION, "close");

            ContentType videoCt = parseContentType(videoMediaType);
            MultipartEntityBuilder multipart = MultipartEntityBuilder.create().setCharset(UTF_8);
            multipart.addPart("video", new FileBody(videoFile.toFile(), videoCt, videoFilename));
            multipart.addPart("timeline", new FileBody(
                    timelineFile.toFile(),
                    ContentType.APPLICATION_JSON.withCharset(UTF_8),
                    "timeline.json"));
            multipart.addTextBody("analysis_type", analysisType, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            request.setEntity(multipart.build());

            response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            if (!handle.attachResponse(response)) {
                response.close(CloseMode.IMMEDIATE);
                return RenderOutcome.failed("RENDER_ABORTED", "영상 생성 작업이 중단되었습니다.");
            }

            int status = response.getCode();
            var contentTypeHeader = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
            String contentType = contentTypeHeader == null ? null : contentTypeHeader.getValue();
            var entity = response.getEntity();
            InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();

            if (status != HttpStatus.OK.value()) {
                return parseUpstreamJsonError(status, body);
            }
            if (!isVideoMp4(contentType)) {
                return RenderOutcome.failed(
                        "INVALID_RENDER_RESPONSE",
                        "분석 영상 생성 응답 형식이 올바르지 않습니다.");
            }

            long written = 0L;
            byte[] buffer = new byte[STREAM_BUFFER_BYTES];
            try (InputStream in = body;
                    OutputStream out = Files.newOutputStream(
                            partOutputFile,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (handle.isAborted()) {
                        return RenderOutcome.failed("RENDER_ABORTED", "영상 생성 작업이 중단되었습니다.");
                    }
                    written += read;
                    if (written > maxOutputFileBytes) {
                        return RenderOutcome.failed(
                                "EXPORT_FILE_TOO_LARGE",
                                "생성된 분석 영상 크기가 허용 한도를 초과했습니다.");
                    }
                    out.write(buffer, 0, read);
                    if (bytesProgressCallback != null) {
                        bytesProgressCallback.accept(written);
                    }
                }
                out.flush();
            }

            if (written <= 0L) {
                return RenderOutcome.failed("EMPTY_RENDER_OUTPUT", "생성된 분석 영상이 비어 있습니다.");
            }

            succeeded = true;
            return RenderOutcome.success(written);
        } catch (IOException exception) {
            if (handle.isAborted()) {
                return RenderOutcome.failed("RENDER_ABORTED", "영상 생성 작업이 중단되었습니다.");
            }
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
            boolean timeout = cause instanceof SocketTimeoutException;
            return RenderOutcome.failed(
                    timeout ? "RENDER_TIMEOUT" : "RENDER_UPSTREAM_ERROR",
                    timeout
                            ? "분석 영상 생성 처리 시간이 초과되었습니다."
                            : "분석 영상 생성 중 통신 오류가 발생했습니다.");
        } finally {
            handle.clear(client, request, response);
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            client.close(CloseMode.IMMEDIATE);
            if (!succeeded) {
                deleteQuietly(partOutputFile);
            }
        }
    }

    private RenderOutcome parseUpstreamJsonError(int status, InputStream body) {
        String code = "RENDER_FAILED";
        String message = "분석 영상 생성에 실패했습니다. (HTTP " + status + ")";
        try (InputStream in = body) {
            byte[] bytes = in.readNBytes(MAX_ERROR_BODY_BYTES);
            if (bytes.length > 0) {
                JsonNode root = jsonMapper.readTree(bytes);
                if (root != null && root.isObject()) {
                    String parsedCode = root.path("code").asString("").trim();
                    String parsedMsg = root.path("message").asString("").trim();
                    if (!parsedCode.isEmpty()) {
                        code = sanitizeCode(parsedCode);
                    }
                    if (!parsedMsg.isEmpty()) {
                        message = sanitizeMessage(parsedMsg);
                    } else if (root.path("detail").isString() && !root.path("detail").asString().isBlank()) {
                        message = sanitizeMessage(root.path("detail").asString());
                    }
                }
            }
        } catch (IOException | JacksonException ignored) {
        }
        return RenderOutcome.failed(code, message);
    }

    private CloseableHttpClient openClient() {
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

    private static boolean isVideoMp4(String header) {
        if (header == null || header.isBlank()) {
            return false;
        }
        try {
            MediaType ct = MediaType.parseMediaType(header);
            return "video".equalsIgnoreCase(ct.getType()) && "mp4".equalsIgnoreCase(ct.getSubtype());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String sanitizeCode(String raw) {
        String cleaned = raw.replaceAll("[^a-zA-Z0-9_-]", "_").toUpperCase(Locale.ROOT);
        if (cleaned.isEmpty()) {
            return "RENDER_FAILED";
        }
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    /**
     * 브라우저로 내부 Python 주소나 서버 로컬 파일 경로가 노출되지 않도록 오류 메시지를 정제한다.
     */
    private static String sanitizeMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "분석 영상 생성에 실패했습니다.";
        }
        String sanitized = raw
                .replaceAll("https?://\\S+", "[internal-service]")
                .replaceAll("[A-Za-z]:\\\\[^\\s\"']+", "[internal-path]")
                .replaceAll("(?<!\\S)/(?:[\\w.-]+/){2,}[\\w.-]*", "[internal-path]")
                .replaceAll("\\s+", " ")
                .trim();
        if (sanitized.isEmpty()) {
            return "분석 영상 생성에 실패했습니다.";
        }
        return sanitized.length() > 300 ? sanitized.substring(0, 300) : sanitized;
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    public record RenderOutcome(boolean success, long bytesWritten, String errorCode, String errorMessage) {
        public static RenderOutcome success(long bytesWritten) {
            return new RenderOutcome(true, bytesWritten, null, null);
        }

        public static RenderOutcome failed(String errorCode, String errorMessage) {
            return new RenderOutcome(false, 0L, errorCode, errorMessage);
        }
    }

    public static final class RenderHandle {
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
