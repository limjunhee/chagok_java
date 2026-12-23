package com.example.chagok.Parking_record.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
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
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.DefaultUriBuilderFactory;
import org.springframework.web.util.UriBuilder;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class VehicleMatchService {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final String INVALID_RESPONSE = "차량 매칭 서버의 응답 형식이 올바르지 않습니다.";

    private final RestClient vehicleMatchApi;
    private final DefaultUriBuilderFactory streamingUris;
    private final ConnectionConfig streamingConnectionConfig;
    private final ObjectReader jsonReader;
    private final ObjectReader eventReader;
    private final ObjectWriter eventWriter;

    public VehicleMatchService(
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.vehicle-match-api.read-timeout:PT45M}") String readTimeout,
            JsonMapper jsonMapper) {
        Duration timeout = Duration.parse(readTimeout);
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        vehicleMatchApi = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
        streamingUris = new DefaultUriBuilderFactory(baseUrl);
        streamingConnectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                .setSocketTimeout(Timeout.of(timeout))
                .build();
        jsonReader = jsonMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        eventReader = jsonReader.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        eventWriter = jsonMapper.writer().without(SerializationFeature.INDENT_OUTPUT);
    }

    public ResponseEntity<?> analyze(MultipartFile plateVideo, MultipartFile parkingVideo) {
        requireVideos(plateVideo, parkingVideo);

        String sessionId = UUID.randomUUID().toString();
        ResponseEntity<byte[]> scan = scan(sessionId, plateVideo, 1);
        if (!scan.getStatusCode().isSameCodeAs(HttpStatus.OK)) {
            return scan;
        }

        ResponseEntity<byte[]> parking = matchParking(sessionId, parkingVideo);
        if (!parking.getStatusCode().isSameCodeAs(HttpStatus.OK)) {
            return parking;
        }

        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(
                analysisResult(sessionId, readJsonObject(scan.getBody()), readJsonObject(parking.getBody())));
    }

    public void analyzeStream(MultipartFile plateVideo, MultipartFile parkingVideo, HttpServletResponse response) {
        requireVideos(plateVideo, parkingVideo);
        String sessionId = UUID.randomUUID().toString();
        var stream = new AnalysisStream(sessionId, response);
        CloseableHttpClient client = openStreamingClient();

        try {
            JsonNode scan = streamStage(client, stream, Stage.SCAN, plateVideo, uri -> uri
                    .path("/vehicle-match/{sessionId}/scan/stream").queryParam("step", 1).build(sessionId));
            if (scan == null) {
                return;
            }

            JsonNode parking = streamStage(client, stream, Stage.PARKING, parkingVideo, uri -> uri
                    .path("/vehicle-match/{sessionId}/parking/stream").build(sessionId));
            if (parking != null) {
                stream.send("complete", analysisResult(sessionId, scan, parking));
            }
        } catch (UncheckedIOException disconnected) {
            // A failed response write ends the relay. The upstream body closes before returning here.
        } finally {
            client.close(CloseMode.IMMEDIATE);
        }
    }

    private static void requireVideos(MultipartFile plateVideo, MultipartFile parkingVideo) {
        if (plateVideo.isEmpty() || parkingVideo.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "번호판 영상과 주차 영상이 모두 필요합니다.");
        }
    }

    private static Map<String, Object> analysisResult(String sessionId, JsonNode scan, JsonNode parking) {
        return Map.of("result", Map.of("session_id", sessionId, "scan", scan, "parking", parking));
    }

    private JsonNode readJsonObject(byte[] body) {
        try {
            JsonNode json = body == null ? null : jsonReader.readTree(body);
            if (json != null && json.isObject()) {
                return json;
            }
        } catch (JacksonException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, INVALID_RESPONSE, exception);
        }
        throw invalidResponse();
    }

    public ResponseEntity<byte[]> scan(String sessionId, MultipartFile file, int step) {
        return sendVideo(file, uri -> uri.path("/vehicle-match/{sessionId}/scan")
                .queryParam("step", step)
                .build(sessionId));
    }

    public ResponseEntity<byte[]> matchParking(String sessionId, MultipartFile file) {
        return sendVideo(file, uri -> uri.path("/vehicle-match/{sessionId}/parking").build(sessionId));
    }

    private ResponseEntity<byte[]> sendVideo(MultipartFile file, Function<UriBuilder, URI> endpoint) {
        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        multipart.add("file", file.getResource());

        try {
            return vehicleMatchApi.post()
                    .uri(endpoint)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(multipart)
                    .exchange((request, response) -> {
                        var result = ResponseEntity.status(response.getStatusCode());
                        MediaType contentType = response.getHeaders().getContentType();
                        if (contentType != null) {
                            result.contentType(contentType);
                        }
                        return result.body(response.getBody().readAllBytes());
                    });
        } catch (ResourceAccessException exception) {
            throw connectionFailure(exception);
        } catch (RestClientException exception) {
            throw responseFailure(exception);
        }
    }

    private CloseableHttpClient openStreamingClient() {
        // Each analysis has its own connection manager and makes its two calls sequentially.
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

    private JsonNode streamStage(CloseableHttpClient client, AnalysisStream stream, Stage stage, MultipartFile file,
            Function<UriBuilder, URI> endpoint) {
        var request = new HttpPost(endpoint.apply(streamingUris.builder()));
        request.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_NDJSON_VALUE);
        request.setHeader(HttpHeaders.CONNECTION, "close");
        MediaType videoType = MediaTypeFactory.getMediaType(file.getResource()).orElse(MediaType.APPLICATION_OCTET_STREAM);
        try (InputStream video = file.getInputStream()) {
            request.setEntity(MultipartEntityBuilder.create().setCharset(UTF_8)
                    .addBinaryBody("file", video, ContentType.parse(videoType.toString()), file.getOriginalFilename())
                    .build());
            var response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
            try {
                var header = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
                String contentType = header == null ? null : header.getValue();
                var entity = response.getEntity();
                InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();
                int status = response.getCode();
                if (status != HttpStatus.OK.value()) {
                    stream.httpFailure(stage, status, contentType, body);
                    return null;
                }
                requireNdjson(contentType);
                return relayEvents(body, stream, stage);
            } finally {
                // A terminal event or downstream disconnect can leave unread chunks on the connection.
                response.close(CloseMode.IMMEDIATE);
            }
        } catch (IOException exception) {
            stream.failure(stage, connectionFailure(exception));
        } catch (ResponseStatusException exception) {
            stream.failure(stage, exception);
        }
        return null;
    }

    private static void requireNdjson(String header) {
        try {
            if (header != null) {
                MediaType contentType = MediaType.parseMediaType(header);
                if (MediaType.APPLICATION_NDJSON.equalsTypeAndSubtype(contentType)
                        && (contentType.getCharset() == null || UTF_8.equals(contentType.getCharset()))) {
                    return;
                }
            }
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, INVALID_RESPONSE, exception);
        }
        throw invalidResponse();
    }

    private JsonNode relayEvents(InputStream body, AnalysisStream stream, Stage stage) throws IOException {
        var input = new BufferedInputStream(body);
        while (true) {
            JsonNode event = readEvent(input);
            if (event == null || !event.isObject()) {
                throw invalidResponse();
            }
            log.info("자료를 받았습니다");
            JsonNode data = event.path("data");
            if (!data.isObject() || !stream.sessionId.equals(event.path("session_id").asString(""))) {
                throw invalidResponse();
            }

            String type = event.path("type").asString("");
            if (stage.completeEvent.equals(type)) {
                if (stage == Stage.SCAN) {
                    stream.send(event);
                }
                return data;
            }
            if ("error".equals(type) && stage.validError(data)) {
                stream.send(event);
                return null;
            }
            if (!stage.vehicleEvent.equals(type) || !data.path("vehicle").isObject()
                    || !data.path("result").isString()) {
                throw invalidResponse();
            }
            stream.send(event);
        }
    }

    private JsonNode readEvent(InputStream input) throws IOException {
        var line = new ByteArrayOutputStream();
        try {
            int character;
            while ((character = input.read()) != '\n') {
                if (character == -1) {
                    throw invalidResponse();
                }
                line.write(character);
            }
            String json = UTF_8.newDecoder().decode(ByteBuffer.wrap(line.toByteArray())).toString();
            return eventReader.readTree(json);
        } catch (CharacterCodingException | JacksonException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, INVALID_RESPONSE, exception);
        }
    }

    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, INVALID_RESPONSE);
    }

    private static ResponseStatusException connectionFailure(Exception exception) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
        if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
            return new ResponseStatusException(
                    HttpStatus.GATEWAY_TIMEOUT, "차량 매칭 서버 응답 시간이 초과됐습니다.", exception);
        }
        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "차량 매칭 서버에 연결할 수 없습니다.", exception);
    }

    private static ResponseStatusException responseFailure(RestClientException exception) {
        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "차량 매칭 서버의 응답을 처리할 수 없습니다.", exception);
    }

    private enum Stage {
        SCAN("scan"), PARKING("parking");

        private final String label;
        private final String completeEvent;
        private final String vehicleEvent;

        Stage(String label) {
            this.label = label;
            completeEvent = label + "_complete";
            vehicleEvent = label + "_vehicle";
        }

        boolean validError(JsonNode data) {
            JsonNode status = data.path("status");
            return label.equals(data.path("stage").asString("")) && status.isIntegralNumber()
                    && status.canConvertToInt() && status.asInt() >= 400 && status.asInt() <= 599
                    && data.path("message").isString() && !data.path("message").asString().isBlank();
        }
    }

    private final class AnalysisStream {
        private final String sessionId;
        private final HttpServletResponse response;
        private boolean ndjson;

        AnalysisStream(String sessionId, HttpServletResponse response) {
            this.sessionId = sessionId;
            this.response = response;
        }

        void send(String type, Object data) {
            send(Map.of("type", type, "session_id", sessionId, "data", data));
        }

        void send(Object event) {
            byte[] line = eventWriter.writeValueAsBytes(event);
            if (!ndjson) {
                response.setContentType("application/x-ndjson;charset=UTF-8");
                response.setHeader("X-Accel-Buffering", "no");
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
                ndjson = true;
            }
            try {
                var output = response.getOutputStream();
                output.write(line);
                output.write('\n');
                response.flushBuffer();
            } catch (IOException disconnected) {
                throw new UncheckedIOException(disconnected);
            }
        }

        void failure(Stage stage, ResponseStatusException exception) {
            if (!response.isCommitted()) {
                response.resetBuffer();
                throw exception;
            }
            if (ndjson) {
                sendError(stage, exception.getStatusCode().value(), exception.getReason(), null);
            }
        }

        void httpFailure(Stage stage, int status, String contentType, InputStream body) throws IOException {
            if (response.isCommitted()) {
                sendError(stage, status, "차량 매칭 서버가 요청을 처리하지 못했습니다.", readErrorDetail(contentType, body));
                return;
            }

            response.setStatus(status);
            response.setContentType(contentType);
            byte[] buffer = new byte[8192];
            int count;
            while ((count = body.read(buffer)) != -1) {
                try {
                    response.getOutputStream().write(buffer, 0, count);
                } catch (IOException disconnected) {
                    throw new UncheckedIOException(disconnected);
                }
            }
        }

        private void sendError(Stage stage, int status, String message, JsonNode detail) {
            var error = new HashMap<String, Object>();
            error.put("stage", stage.label);
            error.put("status", status);
            error.put("message", message);
            if (detail != null) {
                error.put("detail", detail);
            }
            send("error", error);
        }

        private JsonNode readErrorDetail(String header, InputStream body) {
            try {
                MediaType contentType = header == null ? null : MediaType.parseMediaType(header);
                if (contentType != null && (MediaType.APPLICATION_JSON.includes(contentType)
                        || contentType.getSubtype().endsWith("+json"))) {
                    JsonNode error = jsonReader.without(StreamReadFeature.AUTO_CLOSE_SOURCE).readTree(body);
                    return error == null ? null : error.get("detail");
                }
            } catch (JacksonException | IllegalArgumentException exception) {
                return null;
            }
            return null;
        }
    }
}
