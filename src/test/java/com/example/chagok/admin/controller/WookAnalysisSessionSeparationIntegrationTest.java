package com.example.chagok.admin.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookAnalysisResultV2Repository;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookParkingOnlyPersistenceService;
import com.example.chagok.admin.service.WookParkingOnlyService;
import com.example.chagok.admin.service.WookPersistenceV2Service;
import com.example.chagok.admin.service.WookServiceV2;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class WookAnalysisSessionSeparationIntegrationTest {

    private static final String BOUNDARY = "wook-sep-boundary";
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpServer pythonServer;
    private ConfigurableApplicationContext app;
    private String origin;
    private String adminToken;

    @BeforeAll
    void start() throws IOException {
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/admin/wook-parking-only/analyze", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                String sid = extractField(body, "session_id");
                startNdjson(exchange);
                writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"type\":\"completed\",\"data\":{\"results\":["
                        + "{\"analysis_vehicle_id\":\"po-1\",\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"]}"
                        + "]}}");
            }
        });
        pythonServer.createContext("/wook-analysis/v2/", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                String sid = extractField(body, "session_id");
                String path = exchange.getRequestURI().getPath();
                startNdjson(exchange);
                if (path.endsWith("/plate")) {
                    writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"source\":\"plate\",\"seq\":1,"
                            + "\"type\":\"plate_result\",\"video_time_sec\":1.0,"
                            + "\"data\":{\"entry_order\":1,\"plate\":\"12가3456\",\"ocr_status\":\"OK\"}}");
                    writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"source\":\"plate\",\"seq\":2,"
                            + "\"type\":\"source_complete\",\"video_time_sec\":2.0,\"data\":{}}");
                } else {
                    writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"source\":\"parking\",\"seq\":1,"
                            + "\"type\":\"vehicle_entered\",\"video_time_sec\":1.1,"
                            + "\"data\":{\"entry_order\":1,\"analysis_vehicle_id\":\"v2-1\",\"initial_track_id\":1}}");
                    writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"source\":\"parking\",\"seq\":2,"
                            + "\"type\":\"parking_changed\",\"video_time_sec\":1.8,"
                            + "\"data\":{\"analysis_vehicle_id\":\"v2-1\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"]}}");
                    writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"source\":\"parking\",\"seq\":3,"
                            + "\"type\":\"source_complete\",\"video_time_sec\":2.0,\"data\":{}}");
                }
            }
        });
        pythonServer.start();

        app = new SpringApplicationBuilder(CombinedTestApp.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "--app.wook-parking-only.read-timeout=PT5S",
                "--app.wook-v2.read-timeout=PT5S",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--jwt.expiration-ms=300000");
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");

        BranchEntity branch1 = BranchEntity.builder().branchId(1L).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        FloorEntity floor10 = FloorEntity.builder().floorId(10L).branch(branch1).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        ZoneEntity zone100 = new ZoneEntity(floor10, "A", "A구역");
        ReflectionTestUtils.setField(zone100, "zoneId", 100L);
        SeatEntity seat101 = new SeatEntity(zone100, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat101, "seatId", 101L);
        seat101.updateOccupancy(OccupancyStatus.EMPTY, null);
        AdminEntity admin1 = AdminEntity.builder().adminId(10L).branch(branch1)
                .name("강남관리자").loginId("admin1").password("x").build();

        when(app.getBean(AdminRepository.class).findById(10L)).thenReturn(Optional.of(admin1));
        when(app.getBean(BranchRepository.class).findById(1L)).thenReturn(Optional.of(branch1));
        when(app.getBean(FloorRepository.class).findById(10L)).thenReturn(Optional.of(floor10));
        when(app.getBean(ZoneRepository.class).findById(100L)).thenReturn(Optional.of(zone100));
        when(app.getBean(SeatRepository.class).findAllByZone_ZoneId(100L)).thenReturn(List.of(seat101));
        when(app.getBean(WookZoneLayoutV2Repository.class).findById(anyLong())).thenReturn(Optional.empty());
        when(app.getBean(WookParkingOnlyRepository.class).findOpenRecordSeatIdsByZoneId(100L)).thenReturn(List.of());

        adminToken = app.getBean(JwtProvider.class).createToken(10L, LoginUser.ROLE_ADMIN);
    }

    @AfterAll
    void stop() {
        if (app != null) {
            app.close();
        }
        if (pythonServer != null) {
            pythonServer.stop(0);
        }
    }

    @Test
    void parkingOnlyAndPlateMatchSessionsNeverOverwriteOrResetEachOther() throws Exception {
        // 1) Start & finish 주차하기 session (retention=1.8)
        String poSid1 = startParkingOnly("1.8");
        JsonNode poLatest1 = waitCompleted("/api/admin/wook-parking-only/sessions/latest?branchId=1");
        assertThat(poLatest1.path("sessionId").asString()).isEqualTo(poSid1);
        assertThat(poLatest1.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(1.8);

        // 2) Start & finish 번호판 매칭 + 주차하기 session (retention=2.5, step=3, lost=25, ocr=18)
        String v2Sid1 = startV2("2.5", "3", "25", "18");
        JsonNode v2Latest1 = waitCompleted("/api/admin/wook-analysis/v2/sessions/latest?branchId=1");
        assertThat(v2Latest1.path("session_id").asString()).isEqualTo(v2Sid1);
        assertThat(v2Latest1.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.5);
        assertThat(v2Latest1.path("analysisOptions").path("plateFrameStep").asInt()).isEqualTo(3);

        // 주차하기 latest MUST still be poSid1 with its own results & options!
        JsonNode poStill1 = jsonMapper.readTree(get("/api/admin/wook-parking-only/sessions/latest?branchId=1").body());
        assertThat(poStill1.path("sessionId").asString()).isEqualTo(poSid1);
        assertThat(poStill1.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(1.8);
        assertThat(poStill1.path("results").get(0).path("analysisVehicleId").asString()).isEqualTo("po-1");

        // 3) Start a NEW 주차하기 session (retention=2.9) -> replaces ONLY 주차하기, NOT V2!
        String poSid2 = startParkingOnly("2.9");
        JsonNode poLatest2 = waitCompleted("/api/admin/wook-parking-only/sessions/latest?branchId=1");
        assertThat(poLatest2.path("sessionId").asString()).isEqualTo(poSid2);
        assertThat(poLatest2.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.9);

        // V2 latest MUST still be v2Sid1 with its own results & options!
        JsonNode v2Still1 = jsonMapper.readTree(get("/api/admin/wook-analysis/v2/sessions/latest?branchId=1").body());
        assertThat(v2Still1.path("session_id").asString()).isEqualTo(v2Sid1);
        assertThat(v2Still1.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.5);
        assertThat(v2Still1.path("vehicles").get(0).path("analysis_vehicle_id").asString()).isEqualTo("v2-1");
    }

    private String startParkingOnly(String retention) throws Exception {
        StringBuilder sb = new StringBuilder();
        field(sb, "branchId", "1");
        field(sb, "floorId", "10");
        field(sb, "zoneId", "100");
        field(sb, "parkingEngine", "geometry");
        field(sb, "vehicleRetentionSec", retention);
        file(sb, "parkingVideo", "parking.mp4");
        sb.append("--").append(BOUNDARY).append("--\r\n");

        var res = post("/api/admin/wook-parking-only/sessions", sb.toString());
        assertThat(res.statusCode()).isEqualTo(202);
        return jsonMapper.readTree(res.body()).path("sessionId").asString();
    }

    private String startV2(String retention, String step, String lost, String ocr) throws Exception {
        StringBuilder sb = new StringBuilder();
        file(sb, "plateVideo", "plate.mp4");
        file(sb, "parkingVideo", "parking.mp4");
        field(sb, "zoneId", "100");
        field(sb, "parkingEngine", "geometry");
        field(sb, "execution", "parallel");
        field(sb, "persist", "false");
        field(sb, "vehicleRetentionSec", retention);
        field(sb, "plateFrameStep", step);
        field(sb, "plateLostFrames", lost);
        field(sb, "plateMaxOcrRuns", ocr);
        sb.append("--").append(BOUNDARY).append("--\r\n");

        var res = post("/api/admin/wook-analysis/v2/sessions", sb.toString());
        assertThat(res.statusCode()).isEqualTo(202);
        return jsonMapper.readTree(res.body()).path("session_id").asString();
    }

    private JsonNode waitCompleted(String path) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            var res = get(path);
            if (res.statusCode() == 200) {
                last = jsonMapper.readTree(res.body());
                if ("COMPLETED".equals(last.path("status").asString())) {
                    return last;
                }
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Did not complete in time: " + last);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .GET().build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> post(String path, String multipartBody) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofString(multipartBody, UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private static void field(StringBuilder sb, String name, String val) {
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                .append(val).append("\r\n");
    }

    private static void file(StringBuilder sb, String name, String filename) {
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name)
                .append("\"; filename=\"").append(filename).append("\"\r\n")
                .append("Content-Type: video/mp4\r\n\r\n")
                .append("FAKE_BYTES\r\n");
    }

    private static void startNdjson(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_NDJSON_VALUE);
        exchange.sendResponseHeaders(200, 0);
    }

    private static void writeLine(HttpExchange exchange, String line) throws IOException {
        exchange.getResponseBody().write((line + "\n").getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    private static String extractField(String body, String name) {
        Pattern p = Pattern.compile("name=\"" + Pattern.quote(name) + "\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n(.*?)\\r\\n--", Pattern.DOTALL);
        Matcher m = p.matcher(body);
        assertThat(m.find()).isTrue();
        return m.group(1).trim();
    }

    static class NoopTxManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() throws TransactionException { return new Object(); }
        @Override protected void doBegin(Object t, TransactionDefinition d) throws TransactionException {}
        @Override protected void doCommit(DefaultTransactionStatus s) throws TransactionException {}
        @Override protected void doRollback(DefaultTransactionStatus s) throws TransactionException {}
    }

    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import({
            WookParkingOnlyController.class,
            WookParkingOnlyService.class,
            WookParkingOnlyPersistenceService.class,
            WookControllerV2.class,
            WookServiceV2.class,
            WookPersistenceV2Service.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class CombinedTestApp {
        @Bean PlatformTransactionManager transactionManager() { return new NoopTxManager(); }
        @Bean AdminRepository adminRepository() { return mock(AdminRepository.class); }
        @Bean BranchRepository branchRepository() { return mock(BranchRepository.class); }
        @Bean FloorRepository floorRepository() { return mock(FloorRepository.class); }
        @Bean ZoneRepository zoneRepository() { return mock(ZoneRepository.class); }
        @Bean SeatRepository seatRepository() { return mock(SeatRepository.class); }
        @Bean VehicleRepository vehicleRepository() { return mock(VehicleRepository.class); }
        @Bean ParkingRecordRepository parkingRecordRepository() { return mock(ParkingRecordRepository.class); }
        @Bean WookAnalysisResultV2Repository wookAnalysisResultV2Repository() { return mock(WookAnalysisResultV2Repository.class); }
        @Bean WookZoneLayoutV2Repository wookZoneLayoutV2Repository() { return mock(WookZoneLayoutV2Repository.class); }
        @Bean WookParkingOnlyRepository wookParkingOnlyRepository() { return mock(WookParkingOnlyRepository.class); }
    }
}
