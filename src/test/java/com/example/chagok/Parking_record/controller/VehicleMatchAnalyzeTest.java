package com.example.chagok.Parking_record.controller;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.chagok.ChagokApplication;
import com.example.chagok.Parking_record.service.VehicleMatchService;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(15)
class VehicleMatchAnalyzeTest {
    private static final String ANALYZE_PATH = "/api/vehicle-match/analyze";
    private static final String STREAM_PATH = ANALYZE_PATH + "/stream";
    private static final String BOUNDARY = "test-video-boundary";
    private static final String SCAN_VEHICLE = "{\"vehicle\":{\"vehicle_id\":1},\"result\":\"12가3456\"}";
    private static final String PARKING_VEHICLE = "{\"vehicle\":{\"vehicle_id\":1},\"result\":\"unmatched\"}";
    private static final String PARKING_UPDATED = "{\"vehicle\":{\"vehicle_id\":1},\"result\":\"12가3456\"}";
    private static final MockMultipartFile PLATE_VIDEO = new MockMultipartFile(
            "plateVideo", "plate.mp4", "video/mp4", new byte[] {0, 8, (byte) 0xff});
    private static final MockMultipartFile PARKING_VIDEO = new MockMultipartFile(
            "parkingVideo", "parking.mp4", "video/mp4", new byte[] {0, 9, (byte) 0xfe});
    private static final String SCAN_JSON = """
            {"scan_results":[{"plate":"12가3456","confidence":0.9876543210123456789}],"frame_count":14}
            """;
    private static final String PARKING_JSON = """
            {
              "matches":[{"vehicle_id":1,"plate":"12가3456"}],
              "vehicles":[
                {"id":1,"status":"matched"},
                {"id":2,"error":"analysis failed"},
                {"id":3,"status":"unmatched","plate":null}
              ],
              "remaining_plates":["78나9012"],
              "extra":{"frames":[1,18],"complete":true}
            }
            """;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient browser = HttpClient.newHttpClient();
    private final Queue<PythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();
    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private ConfigurableApplicationContext app;
    private String origin;
    private String adminToken;

    @AfterAll
    void stopServers() {
        if (app != null) {
            app.close();
        }
        if (pythonServer != null) {
            pythonServer.stop(0);
        }
    }

    @BeforeEach
    void resetPython() {
        pythonRequests.clear();
        pythonHandler = exchange -> sendJson(exchange, new PythonResponse(500, "{\"detail\":\"unexpected request\"}"));
    }

    @Test
    void sendsBothVideosInOrderWithOneSessionAndReturnsTheFullJson() throws Exception {
        MockMvc mvc = startPython(new PythonResponse(200, SCAN_JSON), new PythonResponse(200, PARKING_JSON));

        byte[] responseBody = mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO).file(PARKING_VIDEO))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsByteArray();

        var jsonReader = jsonMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        JsonNode response = jsonReader.readTree(responseBody);
        JsonNode result = response.get("result");
        String sessionId = result.get("session_id").asString();
        assertThat(UUID.fromString(sessionId).toString()).isEqualTo(sessionId);
        assertThat(response.size()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(3);
        assertThat(result.get("scan")).isEqualTo(jsonReader.readTree(SCAN_JSON));
        assertThat(result.get("parking")).isEqualTo(jsonReader.readTree(PARKING_JSON));

        assertThat(pythonRequests).hasSize(2);
        assertVideoRequest(pythonRequests.remove(), "/vehicle-match/" + sessionId + "/scan", "step=1", PLATE_VIDEO);
        assertVideoRequest(pythonRequests.remove(), "/vehicle-match/" + sessionId + "/parking", null, PARKING_VIDEO);
    }

    @Test
    void returnsTheExactScanErrorAndDoesNotSendTheParkingVideo() throws Exception {
        String error = "{ \"detail\":\"번호판을 처리할 수 없습니다\" }\n";
        MockMvc mvc = startPython(new PythonResponse(422, error), new PythonResponse(200, PARKING_JSON));

        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO).file(PARKING_VIDEO))
                .andExpect(status().is(422))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().bytes(error.getBytes(UTF_8)));

        assertThat(pythonRequests).hasSize(1);
        assertThat(pythonRequests.remove().uri().getPath()).endsWith("/scan");
    }

    @Test
    void returnsTheExactParkingError() throws Exception {
        String error = "{\"detail\":[\"parking analysis unavailable\"]}\n";
        MockMvc mvc = startPython(new PythonResponse(200, SCAN_JSON), new PythonResponse(503, error));

        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO).file(PARKING_VIDEO))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().bytes(error.getBytes(UTF_8)));

        assertThat(pythonRequests).hasSize(2);
    }

    @Test
    void rejectsMissingAndEmptyVideosBeforeCallingPython() throws Exception {
        MockMvc mvc = startPython(new PythonResponse(200, SCAN_JSON), new PythonResponse(200, PARKING_JSON));

        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO)).andExpect(status().isBadRequest());
        mvc.perform(multipart(ANALYZE_PATH).file(PARKING_VIDEO)).andExpect(status().isBadRequest());
        mvc.perform(multipart(ANALYZE_PATH).file(PLATE_VIDEO)
                .file(new MockMultipartFile("parkingVideo", "empty.mp4", "video/mp4", new byte[0])))
                .andExpect(status().isBadRequest());

        assertThat(pythonRequests).isEmpty();
    }

    @Test
    @Timeout(60) // 전체 JPA 컨텍스트 기동을 검증하며, 처리 성능을 측정하는 테스트는 아닙니다.
    void mainApplicationRegistersJpaRepositoriesWithTheTestClassesOnTheClasspath() {
        try (var main = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/startup_check",
                "--spring.jpa.hibernate.ddl-auto=none",
                "--spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
                "--spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
                "--spring.sql.init.mode=never",
                "--app.plate-api.base-url=" + pythonBaseUrl(),
                "--app.web.base-url=http://127.0.0.1:1",
                "--spring.mail.host=127.0.0.1", "--spring.mail.username=",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "--jwt.expiration-ms=300000")) {
            assertThat(main.getBeanNamesForType(StreamTestApplication.class)).isEmpty();
            assertThat(main.getBean(AdminRepository.class)).isNotNull();
        }
    }

    @Test
    void streamsVehiclesBeforeEitherReportAndReturnsTheSameFinalJson() throws Exception {
        var finishScan = new CountDownLatch(1);
        var finishParking = new CountDownLatch(1);
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/scan/stream")) {
                startEvents(exchange);
                String firstEvent = event(exchange, "scan_vehicle", SCAN_VEHICLE);
                byte[] line = firstEvent.getBytes(UTF_8);
                int split = firstEvent.indexOf('가') + 1;
                exchange.getResponseBody().write(line, 0, split);
                exchange.getResponseBody().flush();
                exchange.getResponseBody().write(line, split, line.length - split);
                exchange.getResponseBody().flush();
                awaitRelease(finishScan);
                sendEvents(exchange, event(exchange, "scan_complete", SCAN_JSON));
            } else if (path.endsWith("/parking/stream")) {
                startEvents(exchange);
                sendEvents(exchange, event(exchange, "parking_vehicle", PARKING_VEHICLE)
                        + event(exchange, "parking_vehicle", PARKING_UPDATED));
                awaitRelease(finishParking);
                sendEvents(exchange, event(exchange, "parking_complete", PARKING_JSON));
            } else {
                sendJson(exchange, new PythonResponse(200, path.endsWith("/scan") ? SCAN_JSON : PARKING_JSON));
            }
        };

        String session;
        JsonNode complete;
        try {
            var response = post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO);
            try (var reader = assertStream(response)) {
                JsonNode first = readEvent(reader, "scan_vehicle");
                session = first.get("session_id").asString();
                assertThat(UUID.fromString(session).toString()).isEqualTo(session);
                assertThat(first.get("data")).isEqualTo(parse(SCAN_VEHICLE));
                assertThat(pythonRequests).hasSize(1);
                finishScan.countDown();

                assertThat(readEvent(reader, "scan_complete")).isEqualTo(parse(event(session, "scan_complete", SCAN_JSON)));
                assertThat(readEvent(reader, "parking_vehicle")).isEqualTo(parse(event(session, "parking_vehicle", PARKING_VEHICLE)));
                assertThat(readEvent(reader, "parking_vehicle")).isEqualTo(parse(event(session, "parking_vehicle", PARKING_UPDATED)));
                assertThat(pythonRequests).hasSize(2);
                finishParking.countDown();
                complete = readEvent(reader, "complete");
                assertThat(complete.path("session_id").asString()).isEqualTo(session);
                assertThat(reader.readLine()).isNull();
            }
        } finally {
            finishScan.countDown();
            finishParking.countDown();
        }

        assertVideoRequest(pythonRequests.remove(), "/vehicle-match/" + session + "/scan/stream", "step=1", PLATE_VIDEO);
        assertVideoRequest(pythonRequests.remove(), "/vehicle-match/" + session + "/parking/stream", null, PARKING_VIDEO);

        var legacy = post(ANALYZE_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO);
        assertThat(legacy.statusCode()).isEqualTo(200);
        JsonNode legacyBody = parse(readBody(legacy));
        ((ObjectNode) legacyBody.get("result")).put("session_id", session);
        assertThat(complete.get("data")).isEqualTo(legacyBody);
        assertThat(complete.get("data").path("result").path("scan")).isEqualTo(parse(SCAN_JSON));
    }

    @Test
    void requiresAdminJwtAndBothVideos() throws Exception {
        var jwt = app.getBean(JwtProvider.class);
        assertHttpFailure(post(STREAM_PATH, null, PLATE_VIDEO, PARKING_VIDEO), 401);
        assertHttpFailure(post(STREAM_PATH, jwt.createToken(1L, LoginUser.ROLE_MEMBER), PLATE_VIDEO, PARKING_VIDEO), 403);
        readBodyWithStatus(post(STREAM_PATH, adminToken, PLATE_VIDEO), 400);
        assertHttpFailure(post(STREAM_PATH, adminToken, PLATE_VIDEO,
                new MockMultipartFile("parkingVideo", "empty.mp4", "video/mp4", new byte[0])), 400);
        assertThat(pythonRequests).isEmpty();
    }

    @Test
    void returnsTheExactScanHttpFailureBeforeStartingTheStream() throws Exception {
        String error = "{ \"detail\":\"번호판을 처리할 수 없습니다\" }\n";
        pythonHandler = exchange -> sendJson(exchange, new PythonResponse(422, error));

        var response = post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO);
        assertThat(readBodyWithStatus(response, 422)).isEqualTo(error);
        assertThat(response.headers().firstValue("Content-Type")).hasValue(MediaType.APPLICATION_JSON_VALUE);
        assertThat(pythonRequests).hasSize(1);
    }

    @Test
    void relaysPythonErrorAndNeverStartsParkingAfterScanFailure() throws Exception {
        String error = "{\"stage\":\"scan\",\"status\":422,\"message\":\"스캔 실패\",\"detail\":[\"bad frame\"]}";
        pythonHandler = exchange -> {
            startEvents(exchange);
            sendEvents(exchange, event(exchange, "error", error));
        };

        try (var reader = assertStream(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO))) {
            assertThat(readEvent(reader, "error").get("data")).isEqualTo(parse(error));
            assertThat(reader.readLine()).isNull();
        }
        assertThat(pythonRequests).hasSize(1);
    }

    @Test
    void reportsEofAfterAVehicleAsAnUpstreamErrorAndSkipsParking() throws Exception {
        pythonHandler = exchange -> {
            startEvents(exchange);
            sendEvents(exchange, event(exchange, "scan_vehicle", SCAN_VEHICLE));
        };

        try (var reader = assertStream(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO))) {
            JsonNode vehicle = readEvent(reader, "scan_vehicle");
            assertStreamError(reader, vehicle.path("session_id").asString(), "scan", 502);
        }
        assertThat(pythonRequests).hasSize(1);
    }

    @Test
    void rejectsUnexpectedContentTypeBeforeTheFirstEvent() throws Exception {
        pythonHandler = exchange -> sendJson(exchange, new PythonResponse(200, SCAN_JSON));

        assertHttpFailure(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO), 502);
        assertThat(pythonRequests).hasSize(1);
    }

    @Test
    void returnsBadGatewayWithoutRetryingWhenPythonClosesBeforeHeaders() throws Exception {
        pythonHandler = exchange -> exchange.close();

        assertHttpFailure(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO), 502);
        assertThat(pythonRequests).hasSize(1);
    }

    @Test
    void rejectsWrongSessionAndMalformedEventsBeforeStartingParking() throws Exception {
        pythonHandler = exchange -> {
            startEvents(exchange);
            sendEvents(exchange, event("wrong-session", "scan_complete", SCAN_JSON));
        };
        assertHttpFailure(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO), 502);

        pythonHandler = exchange -> {
            startEvents(exchange);
            sendEvents(exchange, event(exchange, "scan_vehicle", "{\"vehicle\":{},\"result\":null}"));
        };
        assertHttpFailure(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO), 502);
        assertThat(pythonRequests).hasSize(2).allSatisfy(request -> assertThat(request.uri().getPath()).endsWith("/scan/stream"));
    }

    @Test
    void includesPythonHttpStatusAndDetailIfParkingFailsAfterTheStreamStarts() throws Exception {
        pythonHandler = exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/scan/stream")) {
                startEvents(exchange);
                sendEvents(exchange, event(exchange, "scan_complete", SCAN_JSON));
            } else {
                sendJson(exchange, new PythonResponse(503, "{\"detail\":[\"주차 분석 실패\"]}"));
            }
        };

        try (var reader = assertStream(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO))) {
            JsonNode scan = readEvent(reader, "scan_complete");
            JsonNode error = assertStreamError(reader, scan.path("session_id").asString(), "parking", 503);
            assertThat(error.path("detail")).isEqualTo(parse("[\"주차 분석 실패\"]"));
        }
        assertThat(pythonRequests).hasSize(2);
    }

    @Test
    void timesOutBeforeHeadersAndDuringAnIdleBodyWithoutRetrying() throws Exception {
        var releaseHeaders = new CountDownLatch(1);
        var releaseBody = new CountDownLatch(1);
        try {
            pythonHandler = exchange -> awaitRelease(releaseHeaders);
            assertHttpFailure(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO), 504);
            assertThat(pythonRequests).hasSize(1);
            releaseHeaders.countDown();

            pythonHandler = exchange -> {
                startEvents(exchange);
                sendEvents(exchange, event(exchange, "scan_vehicle", SCAN_VEHICLE));
                awaitRelease(releaseBody);
            };
            try (var reader = assertStream(post(STREAM_PATH, adminToken, PLATE_VIDEO, PARKING_VIDEO))) {
                JsonNode vehicle = readEvent(reader, "scan_vehicle");
                assertStreamError(reader, vehicle.path("session_id").asString(), "scan", 504);
            }
            assertThat(pythonRequests).hasSize(2).allSatisfy(request -> assertThat(request.uri().getPath()).endsWith("/scan/stream"));
        } finally {
            releaseHeaders.countDown();
            releaseBody.countDown();
        }
    }

    @Test
    void closesTheUpstreamAndSkipsParkingWhenTheBrowserDisconnectsBeforeScanCompletes() throws Exception {
        var finishScan = new CountDownLatch(1);
        var scanConnectionClosed = new CountDownLatch(1);
        var parkingStarted = new CountDownLatch(1);
        pythonHandler = exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/parking/stream")) {
                parkingStarted.countDown();
                return;
            }
            startEvents(exchange);
            sendEvents(exchange, event(exchange, "scan_vehicle", SCAN_VEHICLE));
            awaitRelease(finishScan);
            try {
                sendEvents(exchange, event(exchange, "scan_complete", SCAN_JSON));
                byte[] unread = new byte[65536];
                for (int i = 0; i < 128; i++) {
                    exchange.getResponseBody().write(unread);
                }
            } catch (IOException connectionClosed) {
                scanConnectionClosed.countDown();
            }
        };

        URI server = URI.create(origin);
        try (var socket = new Socket(server.getHost(), server.getPort())) {
            socket.setSoTimeout(5000);
            socket.setSoLinger(true, 0);
            byte[] body = multipartBody(PLATE_VIDEO, PARKING_VIDEO);
            String headers = "POST " + STREAM_PATH + " HTTP/1.1\r\nHost: " + server.getAuthority()
                    + "\r\nAuthorization: Bearer " + adminToken + "\r\nContent-Type: multipart/form-data; boundary=" + BOUNDARY
                    + "\r\nContent-Length: " + body.length + "\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(ISO_8859_1));
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();

            var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
            assertThat(reader.readLine()).startsWith("HTTP/1.1 200");
            String line;
            do {
                line = reader.readLine();
                assertThat(line).isNotNull();
            } while (!line.contains("\"scan_vehicle\""));
        } finally {
            finishScan.countDown();
        }
        assertThat(scanConnectionClosed.await(5, SECONDS)).isTrue();
        assertThat(parkingStarted.await(300, MILLISECONDS)).isFalse();
        assertThat(pythonRequests).hasSize(1);
    }

    @BeforeAll
    void startServers() throws IOException {
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.createContext("/vehicle-match/", exchange -> {
            try (exchange) {
                URI requestUri = exchange.getRequestURI();
                pythonRequests.add(new PythonRequest(exchange.getRequestMethod(), requestUri,
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        new String(exchange.getRequestBody().readAllBytes(), ISO_8859_1)));
                pythonHandler.handle(exchange);
            }
        });
        pythonServer.start();
        app = new SpringApplicationBuilder(StreamTestApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=" + pythonBaseUrl(), "--app.vehicle-match-api.read-timeout=PT3S",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "--jwt.expiration-ms=300000");
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");
        adminToken = app.getBean(JwtProvider.class).createToken(1L, LoginUser.ROLE_ADMIN);
    }

    private MockMvc startPython(PythonResponse scanResponse, PythonResponse parkingResponse) {
        pythonHandler = exchange -> sendJson(exchange,
                exchange.getRequestURI().getPath().endsWith("/scan") ? scanResponse : parkingResponse);
        VehicleMatchService service = new VehicleMatchService(pythonBaseUrl(), "PT5S", jsonMapper);
        return MockMvcBuilders.standaloneSetup(new VehicleMatchController(service)).build();
    }

    private String pythonBaseUrl() {
        return "http://127.0.0.1:" + pythonServer.getAddress().getPort();
    }

    private HttpResponse<InputStream> post(String path, String token, MockMultipartFile... files) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .header("Accept", path.equals(STREAM_PATH) ? MediaType.APPLICATION_NDJSON_VALUE : MediaType.APPLICATION_JSON_VALUE)
                .header("Origin", "http://localhost:5173")
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody(files)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private static byte[] multipartBody(MockMultipartFile... files) throws IOException {
        var body = new StringBuilder();
        for (MockMultipartFile file : files) {
            body.append("--").append(BOUNDARY).append("\r\nContent-Disposition: form-data; name=\"")
                    .append(file.getName()).append("\"; filename=\"").append(file.getOriginalFilename())
                    .append("\"\r\nContent-Type: video/mp4\r\n\r\n")
                    .append(new String(file.getBytes(), ISO_8859_1)).append("\r\n");
        }
        body.append("--").append(BOUNDARY).append("--\r\n");
        return body.toString().getBytes(ISO_8859_1);
    }

    private static BufferedReader assertStream(HttpResponse<InputStream> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith(MediaType.APPLICATION_NDJSON_VALUE);
        assertThat(response.headers().firstValue("X-Accel-Buffering")).hasValue("no");
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:5173");
        return new BufferedReader(new InputStreamReader(response.body(), UTF_8));
    }

    private void assertHttpFailure(HttpResponse<InputStream> response, int status) throws IOException {
        assertThat(parse(readBodyWithStatus(response, status)).path("status").asInt()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith(MediaType.APPLICATION_JSON_VALUE);
    }

    private static String readBodyWithStatus(HttpResponse<InputStream> response, int status) throws IOException {
        String body = readBody(response);
        assertThat(response.statusCode()).withFailMessage("Response body: %s", body).isEqualTo(status);
        return body;
    }

    private static String readBody(HttpResponse<InputStream> response) throws IOException {
        try (InputStream body = response.body()) {
            return new String(body.readAllBytes(), UTF_8);
        }
    }

    private JsonNode readEvent(BufferedReader reader, String type) throws IOException {
        String line = reader.readLine();
        assertThat(line).isNotNull();
        JsonNode event = parse(line);
        assertThat(event.path("type").asString()).as("NDJSON event %s", line).isEqualTo(type);
        return event;
    }

    private JsonNode assertStreamError(BufferedReader reader, String session, String stage, int status) throws IOException {
        JsonNode event = readEvent(reader, "error");
        assertThat(event.path("session_id").asString()).isEqualTo(session);
        JsonNode data = event.path("data");
        assertThat(data.path("stage").asString()).isEqualTo(stage);
        assertThat(data.path("status").asInt()).isEqualTo(status);
        assertThat(data.path("message").asString()).isNotBlank();
        assertThat(reader.readLine()).isNull();
        return data;
    }

    private JsonNode parse(String json) {
        return jsonMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(json);
    }

    private static void startEvents(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_NDJSON_VALUE);
        exchange.sendResponseHeaders(200, 0);
    }

    private static void sendEvents(HttpExchange exchange, String events) throws IOException {
        exchange.getResponseBody().write(events.getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    private static String event(HttpExchange exchange, String type, String data) {
        return event(exchange.getRequestURI().getPath().split("/")[2], type, data);
    }

    private static String event(String session, String type, String data) {
        return "{\"type\":\"" + type + "\",\"session_id\":\"" + session + "\",\"data\":" + data.replace("\n", "") + "}\n";
    }

    private static void awaitRelease(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(10, SECONDS)) {
                throw new IOException("Test did not release the Python response");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    private static void sendJson(HttpExchange exchange, PythonResponse response) throws IOException {
        byte[] body = response.body().getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(response.status(), body.length);
        exchange.getResponseBody().write(body);
    }

    private static void assertVideoRequest(
            PythonRequest request, String path, String query, MockMultipartFile video) throws IOException {
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getPath()).isEqualTo(path);
        assertThat(request.uri().getQuery()).isEqualTo(query);
        MediaType contentType = MediaType.parseMediaType(request.contentType());
        assertThat(contentType.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
        assertThat(contentType.getParameter("boundary")).isNotBlank();
        assertThat(request.body())
                .contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + video.getOriginalFilename() + "\"")
                .contains("\r\n\r\n" + new String(video.getBytes(), ISO_8859_1) + "\r\n");
    }

    private record PythonRequest(String method, URI uri, String contentType, String body) {}

    private record PythonResponse(int status, String body) {}

    // The test launcher registers this source explicitly. Keep it out of application component scanning.
    @EnableAutoConfiguration
    @Import({VehicleMatchController.class, VehicleMatchService.class, GlobalExceptionHandler.class,
            SecurityConfig.class, JwtProvider.class})
    static class StreamTestApplication {}
}
