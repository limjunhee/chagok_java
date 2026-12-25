package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.entity.mime.ByteArrayBody;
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

import com.example.chagok.admin.model.dto.WookParkingManagementDtos.DetectedSeatItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ImageSize;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WookSeatPhotoAnalysisClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Set<String> ALLOWED_ROWS = Set.of("left", "right");

    private final DefaultUriBuilderFactory uriFactory;
    private final ConnectionConfig connectionConfig;
    private final JsonMapper jsonMapper;

    public WookSeatPhotoAnalysisClient(
            @Value("${app.plate-api.base-url}") String baseUrl,
            @Value("${app.wook-seat-photo.read-timeout:PT2M}") String readTimeout,
            JsonMapper jsonMapper) {
        this.uriFactory = new DefaultUriBuilderFactory(baseUrl);
        this.connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                .setSocketTimeout(Timeout.of(Duration.parse(readTimeout)))
                .build();
        this.jsonMapper = jsonMapper;
    }

    public PythonPhotoAnalysisResult analyze(
            byte[] fileBytes,
            String filename,
            String contentType,
            String expectedAnalysisId,
            Long expectedZoneId,
            String expectedZoneName) {
        BasicHttpClientConnectionManager cm = new BasicHttpClientConnectionManager();
        cm.setConnectionConfig(connectionConfig);
        RequestConfig requestConfig = RequestConfig.custom()
                .setResponseTimeout(connectionConfig.getSocketTimeout())
                .build();

        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(requestConfig)
                .disableAutomaticRetries()
                .build()) {
            HttpPost post = new HttpPost(uriFactory.builder().path("/admin/wook-seat-photo/analyze").build());
            post.setHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
            post.setHeader(HttpHeaders.CONNECTION, "close");

            ContentType fileCt = parseContentType(contentType);
            MultipartEntityBuilder multipart = MultipartEntityBuilder.create().setCharset(UTF_8);
            multipart.addPart("file", new ByteArrayBody(fileBytes, fileCt, filename));
            multipart.addTextBody("analysis_id", expectedAnalysisId, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            multipart.addTextBody("zone_id", String.valueOf(expectedZoneId), ContentType.TEXT_PLAIN.withCharset(UTF_8));
            multipart.addTextBody("zone_name", expectedZoneName, ContentType.TEXT_PLAIN.withCharset(UTF_8));
            post.setEntity(multipart.build());

            try (CloseableHttpResponse response = CloseableHttpResponse.adapt(client.executeOpen(null, post, null))) {
                int status = response.getCode();
                byte[] bodyBytes = response.getEntity() == null
                        ? new byte[0]
                        : readAll(response.getEntity().getContent());
                if (status != HttpStatus.OK.value()) {
                    throw mapUpstreamError(status, bodyBytes);
                }
                return parseAndValidateResponse(bodyBytes, expectedAnalysisId, expectedZoneId, expectedZoneName);
            } finally {
                post.cancel();
            }
        } catch (WookAdminApiException known) {
            throw known;
        } catch (IOException e) {
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
            boolean timeout = cause instanceof SocketTimeoutException;
            throw new WookAdminApiException(
                    timeout ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY,
                    timeout ? "ANALYSIS_TIMEOUT" : "ANALYSIS_UPSTREAM_IO_ERROR",
                    timeout
                            ? "사진 분석 서버 응답 시간이 초과됐습니다."
                            : "사진 분석 서버와 통신하지 못했습니다.");
        }
    }

    private WookAdminApiException mapUpstreamError(int status, byte[] bodyBytes) {
        String code = "UPSTREAM_ERROR";
        String message = "사진 분석 서버 요청에 실패했습니다.";
        Object details = null;
        try {
            if (bodyBytes.length > 0) {
                JsonNode root = jsonMapper.readTree(bodyBytes);
                if (root.isObject()) {
                    String parsedCode = root.path("code").asString("");
                    String parsedMessage = root.path("message").asString("");
                    if (!parsedCode.isBlank()) {
                        code = parsedCode;
                    }
                    if (!parsedMessage.isBlank()) {
                        message = parsedMessage;
                    } else if (root.has("detail") && root.path("detail").isString()) {
                        message = root.path("detail").asString();
                    }
                    if (root.has("details") && !root.path("details").isNull()) {
                        details = jsonMapper.treeToValue(root.path("details"), Object.class);
                    }
                }
            }
        } catch (JacksonException ignored) {
        }

        HttpStatus mapped = switch (status) {
            case 400 -> HttpStatus.BAD_REQUEST;
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            case 415 -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case 422 -> HttpStatus.UNPROCESSABLE_ENTITY;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_GATEWAY;
        };
        return new WookAdminApiException(mapped, code, message, details);
    }

    private PythonPhotoAnalysisResult parseAndValidateResponse(
            byte[] bodyBytes,
            String expectedAnalysisId,
            Long expectedZoneId,
            String expectedZoneName) {
        JsonNode root;
        try {
            root = jsonMapper.readTree(bodyBytes);
        } catch (JacksonException e) {
            throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "INVALID_ANALYSIS_RESPONSE",
                    "사진 분석 응답을 JSON으로 해석할 수 없습니다.");
        }
        if (root == null || !root.isObject()) {
            throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "INVALID_ANALYSIS_RESPONSE",
                    "사진 분석 응답 형식이 올바르지 않습니다.");
        }

        String actualAnalysisId = root.path("analysis_id").asString("");
        if (!expectedAnalysisId.equals(actualAnalysisId)) {
            throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "ANALYSIS_ID_MISMATCH",
                    "사진 분석 응답의 analysis_id가 일치하지 않습니다.");
        }

        JsonNode zoneIdNode = root.path("zone_id");
        if (!zoneIdNode.isIntegralNumber() || zoneIdNode.asLong() != expectedZoneId) {
            throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "ZONE_ID_MISMATCH",
                    "사진 분석 응답의 zone_id가 요청 구역과 일치하지 않습니다.");
        }

        String actualZoneName = root.path("zone_name").asString("").trim();
        if (!expectedZoneName.trim().equalsIgnoreCase(actualZoneName)) {
            throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "ZONE_NAME_MISMATCH",
                    "사진 분석 응답의 zone_name이 요청 구역과 일치하지 않습니다.");
        }

        JsonNode imageSizeNode = root.path("image_size");
        if (!imageSizeNode.isObject()
                || !imageSizeNode.path("width").isIntegralNumber()
                || !imageSizeNode.path("height").isIntegralNumber()) {
            throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_IMAGE_SIZE",
                    "사진 분석 응답의 image_size가 올바르지 않습니다.");
        }
        int width = imageSizeNode.path("width").asInt();
        int height = imageSizeNode.path("height").asInt();
        if (width <= 0 || height <= 0) {
            throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_IMAGE_SIZE",
                    "사진 분석 응답의 이미지 크기가 0 이하입니다.");
        }

        List<String> warnings = new ArrayList<>();
        JsonNode warningsNode = root.path("warnings");
        if (!warningsNode.isMissingNode() && !warningsNode.isNull()) {
            if (!warningsNode.isArray()) {
                throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "INVALID_WARNINGS",
                        "사진 분석 응답의 warnings 형식이 올바르지 않습니다.");
            }
            for (JsonNode w : warningsNode) {
                String text = w.isString() ? w.asString().trim() : w.toString();
                if (!text.isBlank()) {
                    warnings.add(text);
                }
            }
        }
        if (!warnings.isEmpty()) {
            throw new WookAdminApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "ANALYSIS_INCOMPLETE",
                    "검출 경고로 인해 안전한 구역 배치 교체를 진행할 수 없습니다.",
                    Map.of("warnings", warnings));
        }

        JsonNode totalBaysNode = root.path("total_bays");
        JsonNode seatsNode = root.path("seats");
        if (!totalBaysNode.isIntegralNumber() || !seatsNode.isArray()) {
            throw new WookAdminApiException(HttpStatus.BAD_GATEWAY, "INVALID_SEATS_PAYLOAD",
                    "사진 분석 응답의 total_bays 또는 seats 형식이 올바르지 않습니다.");
        }
        int totalBays = totalBaysNode.asInt();
        if (totalBays != seatsNode.size()) {
            throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TOTAL_BAYS_MISMATCH",
                    "total_bays와 검출된 seats 개수가 일치하지 않습니다.");
        }

        List<DetectedSeatItem> seats = new ArrayList<>(seatsNode.size());
        Set<String> seenDetectedIds = new HashSet<>();
        Set<String> seenCanonicalNos = new HashSet<>();

        for (JsonNode s : seatsNode) {
            if (!s.isObject()) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SEAT_ITEM",
                        "검출된 주차면 항목 형식이 올바르지 않습니다.");
            }
            String detectedId = s.path("detected_id").asString("").trim();
            if (detectedId.isEmpty() || !seenDetectedIds.add(detectedId)) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DETECTED_ID",
                        "검출된 주차면의 detected_id가 비어 있거나 중복되었습니다.");
            }
            String seatNo = s.path("seat_no").asString("").trim();
            if (seatNo.isEmpty() || seatNo.length() > 10) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SEAT_NO",
                        "검출된 주차면 번호가 비어 있거나 10자를 초과합니다: " + seatNo);
            }
            String canonical = WookPersistenceV2Service.canonicalSeatNo(seatNo, expectedZoneName);
            if (!seenCanonicalNos.add(canonical)) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DUPLICATE_SEAT_NO",
                        "분석 결과에 중복된 주차면 번호가 포함되어 있습니다: " + seatNo);
            }
            String row = s.path("row").asString("").trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_ROWS.contains(row)) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SEAT_ROW",
                        "주차면 row 값은 left 또는 right여야 합니다: " + row);
            }
            List<List<Double>> polygon = validatePixelPolygon(s.path("polygon"), width, height, detectedId);
            // Python의 UNKNOWN을 절대 EMPTY로 바꾸지 않는다.
            seats.add(new DetectedSeatItem(detectedId, seatNo, row, polygon, "UNKNOWN",
                    confidenceValue(s.path("confidence"))));
        }

        return new PythonPhotoAnalysisResult(new ImageSize(width, height), List.copyOf(seats));
    }

    static Double confidenceValue(JsonNode node) {
        if (node == null || !node.isNumber()) return null;
        double value = node.asDouble();
        return Double.isFinite(value) && value >= 0.0 && value <= 1.0 ? value : null;
    }

    private static List<List<Double>> validatePixelPolygon(
            JsonNode polygonNode, int width, int height, String detectedId) {
        if (!polygonNode.isArray() || polygonNode.size() < 3) {
            throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_POLYGON",
                    "주차면(" + detectedId + ") polygon은 최소 3개 이상의 꼭짓점이 필요합니다.");
        }
        List<List<Double>> points = new ArrayList<>(polygonNode.size());
        for (JsonNode pt : polygonNode) {
            if (!pt.isArray() || pt.size() != 2 || !pt.get(0).isNumber() || !pt.get(1).isNumber()) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_POLYGON",
                        "주차면(" + detectedId + ") polygon 좌표 형식이 올바르지 않습니다.");
            }
            double x = pt.get(0).asDouble();
            double y = pt.get(1).asDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y)
                    || x < 0.0 || x > width || y < 0.0 || y > height) {
                throw new WookAdminApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_POLYGON",
                        "주차면(" + detectedId + ") polygon 좌표가 원본 이미지 범위를 벗어났습니다.");
            }
            points.add(List.of(x, y));
        }
        return List.copyOf(points);
    }

    private static ContentType parseContentType(String raw) {
        if (raw == null || raw.isBlank()) {
            return ContentType.APPLICATION_OCTET_STREAM;
        }
        try {
            return ContentType.parse(raw);
        } catch (Exception e) {
            return ContentType.APPLICATION_OCTET_STREAM;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream stream = in) {
            return stream.readAllBytes();
        }
    }

    public record PythonPhotoAnalysisResult(
            ImageSize imageSize,
            List<DetectedSeatItem> seats) {
    }
}
