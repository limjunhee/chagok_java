package com.example.chagok.admin.controller;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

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
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.persistence.EntityManager;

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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookAnalysisResultV2Entity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookAnalysisResultV2Repository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookPersistenceV2Service;
import com.example.chagok.admin.service.WookServiceV2;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.AuthCookie;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.controller.SeatController;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_seat.service.SeatService;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class WookV2IntegrationTest {

    private static final String BASE = "/api/admin/wook-analysis/v2";
    private static final String BOUNDARY = "wook-v2-test-boundary";
    private static final long BRANCH_1_ID = 1L;
    private static final long BRANCH_2_ID = 2L;
    private static final long ZONE_3_ID = 3L;
    private static final long ZONE_4_ID = 4L;
    private static final long ADMIN_1A_ID = 10L;
    private static final long ADMIN_1B_ID = 11L;
    private static final long ADMIN_2_ID = 20L;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final Queue<CapturedPythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<String> currentRequestBody = new ThreadLocal<>();

    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private ConfigurableApplicationContext app;
    private String origin;
    private String admin1AToken;
    private String admin1BToken;
    private String admin2Token;
    private String memberToken;

    private BranchEntity branch1;
    private BranchEntity branch2;
    private ZoneEntity zone3;
    private ZoneEntity zone4;
    private SeatEntity seat301;
    private SeatEntity seat302;
    private SeatEntity seat303;
    private SeatEntity seat304Inactive;
    private SeatEntity seat401OtherZone;
    private AdminEntity admin1A;
    private AdminEntity admin1B;
    private AdminEntity admin2;

    private final Map<Long, SeatEntity> seatStore = new ConcurrentHashMap<>();
    private final Map<Long, VehicleEntity> vehicleStore = new ConcurrentHashMap<>();
    private final Map<Long, ParkingRecordEntity> recordStore = new ConcurrentHashMap<>();
    private final Map<Long, WookAnalysisResultV2Entity> analysisStore = new ConcurrentHashMap<>();
    private final Map<Long, WookZoneLayoutV2Entity> layoutStore = new ConcurrentHashMap<>();
    private final AtomicLong vehicleSeq = new AtomicLong(100);
    private final AtomicLong recordSeq = new AtomicLong(1000);
    private final AtomicLong analysisSeq = new AtomicLong(5000);

    private ControllableTxManager txManager;

    @BeforeAll
    void startEnvironment() throws IOException {
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/wook-analysis/v2/", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                currentRequestBody.set(body);
                pythonRequests.add(new CapturedPythonRequest(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        body));
                pythonHandler.handle(exchange);
            } finally {
                currentRequestBody.remove();
            }
        });
        pythonServer.start();

        app = bootApp(5000);
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");
        JwtProvider jwt = app.getBean(JwtProvider.class);
        admin1AToken = jwt.createToken(ADMIN_1A_ID, LoginUser.ROLE_ADMIN);
        admin1BToken = jwt.createToken(ADMIN_1B_ID, LoginUser.ROLE_ADMIN);
        admin2Token = jwt.createToken(ADMIN_2_ID, LoginUser.ROLE_ADMIN);
        memberToken = jwt.createToken(99L, LoginUser.ROLE_MEMBER);
        txManager = app.getBean(ControllableTxManager.class);
    }

    private ConfigurableApplicationContext bootApp(int maxEventsPerSession) {
        return new SpringApplicationBuilder(V2TestApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "--app.wook-v2.read-timeout=PT5S",
                "--app.wook-v2.max-events-per-session=" + maxEventsPerSession,
                "--app.wook-v2.options.track-interval-sec=0.25",
                "--app.wook-v2.options.ocr-interval-sec=0.3",
                "--app.wook-v2.options.parking-check-interval-sec=0.5",
                "--app.wook-v2.options.stop-confirm-sec=2.0",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--jwt.expiration-ms=300000");
    }

    @AfterAll
    void stopEnvironment() {
        if (app != null) {
            app.close();
        }
        if (pythonServer != null) {
            pythonServer.stop(0);
        }
    }

    @BeforeEach
    void resetState() {
        pythonRequests.clear();
        seatStore.clear();
        vehicleStore.clear();
        recordStore.clear();
        analysisStore.clear();
        layoutStore.clear();
        vehicleSeq.set(100);
        recordSeq.set(1000);
        analysisSeq.set(5000);
        txManager.reset();

        clearInMemorySessions(app.getBean(WookServiceV2.class));

        branch1 = BranchEntity.builder().branchId(BRANCH_1_ID).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        branch2 = BranchEntity.builder().branchId(BRANCH_2_ID).branchCode("PG002").name("판교점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();

        FloorEntity floorB2 = FloorEntity.builder().floorId(2L).branch(branch1).floorName("B2")
                .floorOrder(-2).floorType(FloorType.NORMAL).active(true).build();
        zone3 = new ZoneEntity(floorB2, "A", "엘리베이터 인접");
        ReflectionTestUtils.setField(zone3, "zoneId", ZONE_3_ID);
        zone4 = new ZoneEntity(floorB2, "B", "전기차 구역");
        ReflectionTestUtils.setField(zone4, "zoneId", ZONE_4_ID);

        seat301 = new SeatEntity(zone3, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat301, "seatId", 301L);
        seat301.updateOccupancy(OccupancyStatus.EMPTY, null);

        seat302 = new SeatEntity(zone3, "A-02", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat302, "seatId", 302L);
        seat302.updateOccupancy(OccupancyStatus.EMPTY, null);

        seat303 = new SeatEntity(zone3, "A-03", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat303, "seatId", 303L);
        seat303.updateOccupancy(OccupancyStatus.EMPTY, null);

        seat304Inactive = new SeatEntity(zone3, "A-04", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat304Inactive, "seatId", 304L);
        seat304Inactive.changeActive(false);

        seat401OtherZone = new SeatEntity(zone4, "B-01", SeatType.EV);
        ReflectionTestUtils.setField(seat401OtherZone, "seatId", 401L);
        seat401OtherZone.updateOccupancy(OccupancyStatus.EMPTY, null);

        seatStore.put(301L, seat301);
        seatStore.put(302L, seat302);
        seatStore.put(303L, seat303);
        seatStore.put(304L, seat304Inactive);
        seatStore.put(401L, seat401OtherZone);

        admin1A = AdminEntity.builder().adminId(ADMIN_1A_ID).branch(branch1).name("강남관리자A").loginId("admin1a").password("x").build();
        admin1B = AdminEntity.builder().adminId(ADMIN_1B_ID).branch(branch1).name("강남관리자B").loginId("admin1b").password("x").build();
        admin2 = AdminEntity.builder().adminId(ADMIN_2_ID).branch(branch2).name("판교관리자").loginId("admin2").password("x").build();

        wireRepositoryMocks(app);
        pythonHandler = exchange -> exchange.sendResponseHeaders(500, -1);
    }

    @Test
    void matchesFifoHeadsImmediatelyRegardlessOfOrderNumbersConsumesOcrErrorAndDeduplicatesAllSources() throws Exception {
        // Demonstrates pure FIFO head matching:
        // - Plate arrives with entry_order=10 (OCR_ERROR), then entry_order=20 ("12가3456"), then entry_order=30 ("34나5678")
        // - Vehicle arrives with entry_order=1 (v1), entry_order=2 (v2), entry_order=3 (v3)
        // - Even though entry_order numbers differ (10 vs 1, 20 vs 2), FIFO queue heads match IMMEDIATELY!
        // - Duplicate plate_result, duplicate vehicle_entered, follow-up parking_changed, and source_complete summary
        //   must NEVER create double matches or re-consume plates!
        var vehicle1Arrived = new CountDownLatch(1);
        var finishStreams = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            if (path.endsWith("/parking")) {
                // Vehicle 1 arrives FIRST (before plate queue has anything)
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 0.5,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":\"t1\"}"));
                // Duplicate vehicle_entered for v1 with new seq must be ignored
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "vehicle_entered", 0.6,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":\"t1-dup\"}"));
                vehicle1Arrived.countDown();
                // Subsequent parking_changed must update v1 ONLY, never enqueue or consume another plate
                writeLine(exchange, pyEvent(sessionId, "parking", 3, "parking_changed", 1.2,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 4, "vehicle_entered", 1.5,
                        "{\"entry_order\":2,\"analysis_vehicle_id\":\"v2\",\"initial_track_id\":\"t2\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 5, "parking_changed", 2.0,
                        "{\"analysis_vehicle_id\":\"v2\",\"version\":2,\"parking_status\":\"PARKED\",\"seat_ids\":[302],\"seat_nos\":[\"A-02\"]}"));
                // Stale reverse version 1 for v2 must be ignored
                writeLine(exchange, pyEvent(sessionId, "parking", 6, "parking_changed", 1.8,
                        "{\"analysis_vehicle_id\":\"v2\",\"version\":1,\"parking_status\":\"NOT_PARKED\",\"seat_ids\":[],\"seat_nos\":[]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 7, "vehicle_entered", 2.5,
                        "{\"entry_order\":3,\"analysis_vehicle_id\":\"v3\",\"initial_track_id\":\"t3\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 8, "parking_changed", 3.0,
                        "{\"analysis_vehicle_id\":\"v3\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[303],\"seat_nos\":[\"A-03\"]}"));
                awaitLatch(finishStreams);
                // source_complete with summary payload must NOT re-enqueue vehicles
                writeLine(exchange, pyEvent(sessionId, "parking", 9, "source_complete", 3.5,
                        "{\"vehicles\":[{\"analysis_vehicle_id\":\"v1\"},{\"analysis_vehicle_id\":\"v2\"}]}"));
            } else {
                awaitLatch(vehicle1Arrived);
                // 1st plate is OCR_ERROR with entry_order=10 -> consumes v1 immediately!
                writeLine(exchange, pyEvent(sessionId, "plate", 1, "plate_result", 0.7,
                        "{\"detection_id\":\"det-ocr-1\",\"entry_order\":10,\"plate\":null,\"ocr_status\":\"OCR_ERROR\"}"));
                // Duplicate OCR_ERROR of same detection_id must NOT be enqueued again!
                writeLine(exchange, pyEvent(sessionId, "plate", 2, "plate_result", 0.8,
                        "{\"detection_id\":\"det-ocr-1\",\"entry_order\":10,\"plate\":null,\"ocr_status\":\"OCR_ERROR\"}"));
                // 2nd plate is OK with entry_order=20 -> consumes v2 immediately!
                writeLine(exchange, pyEvent(sessionId, "plate", 3, "plate_result", 1.6,
                        "{\"detection_id\":\"det-ok-2\",\"entry_order\":20,\"plate\":\"12가 3456\",\"ocr_status\":\"OK\"}"));
                // 3rd plate is ANOTHER OCR_ERROR (different detection_id!) -> null is NOT used as dedupe key, consumes v3!
                writeLine(exchange, pyEvent(sessionId, "plate", 4, "plate_result", 2.6,
                        "{\"detection_id\":\"det-ocr-3\",\"entry_order\":30,\"plate\":null,\"ocr_status\":\"OCR_ERROR\"}"));
                finishStreams.countDown();
                // source_complete summary must NOT re-enqueue plates
                writeLine(exchange, pyEvent(sessionId, "plate", 5, "source_complete", 3.5,
                        "{\"plates\":[{\"entry_order\":10},{\"entry_order\":20}]}"));
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        List<JsonNode> events = readAllEvents(sessionId, 0, admin1AToken, true);
        assertThat(events.get(events.size() - 1).path("data").path("status").asString()).isEqualTo("COMPLETED");

        // Verify match_result events fired BEFORE the last source_complete (immediate FIFO matching!)
        // 번호판·주차 스트림은 따로 도착하므로, 먼저 온 source_complete와는 순서를 비교할 수 없음
        long firstMatchSeq = events.stream()
                .filter(e -> "match_result".equals(e.path("type").asString())
                        && "OCR_ERROR".equals(e.path("data").path("match_status").asString()))
                .findFirst().orElseThrow().path("event_seq").asLong();
        long lastSourceCompleteSeq = events.stream()
                .filter(e -> "source_complete".equals(e.path("type").asString()))
                .reduce((first, second) -> second).orElseThrow().path("event_seq").asLong();
        assertThat(firstMatchSeq).isLessThan(lastSourceCompleteSeq);

        // Exactly 3 confirmed match_results (no double matching!)
        long confirmedMatches = events.stream()
                .filter(e -> "match_result".equals(e.path("type").asString())
                        && List.of("MATCHED", "OCR_ERROR").contains(e.path("data").path("match_status").asString()))
                .count();
        assertThat(confirmedMatches).isEqualTo(3);

        JsonNode snap = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
        assertThat(snap.path("plate_status").asString()).isEqualTo("COMPLETED");
        assertThat(snap.path("parking_status").asString()).isEqualTo("COMPLETED");
        assertThat(snap.path("plate_queue_size").asInt()).isEqualTo(0);
        assertThat(snap.path("vehicle_queue_size").asInt()).isEqualTo(0);
        assertThat(snap.path("plates")).hasSize(3);
        assertThat(snap.path("vehicles")).hasSize(3);

        // v1 got 1st OCR_ERROR, v2 got "12가3456" (NOT shifted to v1!) with version=2, v3 got 2nd OCR_ERROR
        JsonNode v1 = snap.path("vehicles").get(0);
        JsonNode v2 = snap.path("vehicles").get(1);
        JsonNode v3 = snap.path("vehicles").get(2);
        assertThat(v1.path("analysis_vehicle_id").asString()).isEqualTo("v1");
        assertThat(v1.path("plate").isNull()).isTrue();
        assertThat(v1.path("match_status").asString()).isEqualTo("OCR_ERROR");
        assertThat(v1.path("initial_track_id").asString()).isEqualTo("t1");

        assertThat(v2.path("analysis_vehicle_id").asString()).isEqualTo("v2");
        assertThat(v2.path("plate").asString()).isEqualTo("12가3456");
        assertThat(v2.path("match_status").asString()).isEqualTo("MATCHED");
        assertThat(v2.path("version").asInt()).isEqualTo(2);

        assertThat(v3.path("analysis_vehicle_id").asString()).isEqualTo("v3");
        assertThat(v3.path("plate").isNull()).isTrue();
        assertThat(v3.path("match_status").asString()).isEqualTo("OCR_ERROR");
    }

    @Test
    void isolatesOneSourceFailureSoOtherSourceContinuesReceivingResults() throws Exception {
        var plateFailed = new CountDownLatch(1);
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            if (path.endsWith("/plate")) {
                // Plate source fails with HTTP 500 immediately!
                byte[] err = "{\"detail\":\"plate model crashed\"}".getBytes(UTF_8);
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(500, err.length);
                exchange.getResponseBody().write(err);
                plateFailed.countDown();
            } else {
                // Parking source waits until AFTER plate failed, then continues emitting normal results!
                awaitLatch(plateFailed);
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 0.5,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":\"t1\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "parking_changed", 1.5,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 3, "source_complete", 2.0, "{}"));
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        List<JsonNode> events = readAllEvents(sessionId, 0, admin1AToken, true);
        JsonNode complete = events.get(events.size() - 1);

        // Session finishes deterministically as PARTIAL: plate=FAILED, parking=COMPLETED, v1=UNMATCHED
        assertThat(complete.path("data").path("status").asString()).isEqualTo("PARTIAL");
        assertThat(complete.path("data").path("plate_status").asString()).isEqualTo("FAILED");
        assertThat(complete.path("data").path("parking_status").asString()).isEqualTo("COMPLETED");

        JsonNode snap = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
        assertThat(snap.path("plate_status").asString()).isEqualTo("FAILED");
        assertThat(snap.path("parking_status").asString()).isEqualTo("COMPLETED");
        assertThat(snap.path("vehicles")).hasSize(1);
        assertThat(snap.path("vehicles").get(0).path("analysis_vehicle_id").asString()).isEqualTo("v1");
        assertThat(snap.path("vehicles").get(0).path("match_status").asString()).isEqualTo("UNMATCHED");
        assertThat(snap.path("vehicles").get(0).path("parking_status").asString()).isEqualTo("PARKED");
        assertThat(snap.path("vehicle_queue_size").asInt()).isEqualTo(0);
    }

    @Test
    void savesBothNormalAndOcrErrorVehiclesToDbAndPreservesRecordsLookupAfterRestart() throws Exception {
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            if (path.endsWith("/plate")) {
                writeLine(exchange, pyEvent(sessionId, "plate", 1, "plate_result", 0.5,
                        "{\"entry_order\":1,\"plate\":\"12가 3456\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 2, "plate_result", 0.9,
                        "{\"entry_order\":2,\"plate\":null,\"ocr_status\":\"OCR_ERROR\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 3, "source_complete", 1.2, "{}"));
            } else {
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 0.6,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":\"t1\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "vehicle_entered", 1.0,
                        "{\"entry_order\":2,\"analysis_vehicle_id\":\"v2\",\"initial_track_id\":\"t2\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 3, "parking_changed", 1.5,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 4, "parking_changed", 1.8,
                        "{\"analysis_vehicle_id\":\"v2\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[302],\"seat_nos\":[\"A-02\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 5, "source_complete", 2.0, "{}"));
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        readAllEvents(sessionId, 0, admin1AToken, true);

        // Before manual save: nothing written to DB!
        assertThat(vehicleStore).isEmpty();
        assertThat(recordStore).isEmpty();
        assertThat(analysisStore).isEmpty();

        // 1) Save normal matched vehicle v1 -> SAVED, creates VehicleEntity + ParkingRecordEntity + Seat 301 OCCUPIED
        var saveV1 = postSave(sessionId, "v1", 1, admin1AToken, true);
        assertThat(saveV1.statusCode()).isEqualTo(200);
        JsonNode v1Json = jsonMapper.readTree(saveV1.body());
        long recordId1 = v1Json.path("record_id").asLong();
        long vehicleId1 = v1Json.path("vehicle_id").asLong();
        assertThat(v1Json.path("save_status").asString()).isEqualTo("SAVED");
        assertThat(recordId1).isGreaterThan(0);
        assertThat(vehicleId1).isGreaterThan(0);
        assertThat(v1Json.path("seat").path("occupancy_status").asString()).isEqualTo("OCCUPIED");
        assertThat(seat301.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);

        // Idempotent repeat save on v1 returns exact same record_id
        var repeatV1 = postSave(sessionId, "v1", 1, admin1AToken, true);
        assertThat(repeatV1.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(repeatV1.body()).path("record_id").asLong()).isEqualTo(recordId1);
        assertThat(recordStore).hasSize(1);

        // 2) Save OCR_ERROR vehicle v2 -> LOG_ONLY, NO fake VehicleEntity, NO ParkingRecordEntity, seat302 NOT occupied!
        var saveV2 = postSave(sessionId, "v2", 1, admin1AToken, true);
        assertThat(saveV2.statusCode()).isEqualTo(200);
        JsonNode v2Json = jsonMapper.readTree(saveV2.body());
        long analysisId2 = v2Json.path("analysis_record_id").asLong();
        assertThat(v2Json.path("save_status").asString()).isEqualTo("LOG_ONLY");
        assertThat(v2Json.path("record_id").isNull()).isTrue();
        assertThat(v2Json.path("vehicle_id").isNull()).isTrue();
        assertThat(analysisId2).isGreaterThan(0);
        assertThat(vehicleStore).hasSize(1); // Only 12가3456 exists, NEVER a fake vehicle for OCR_ERROR!
        assertThat(recordStore).hasSize(1);
        assertThat(seat302.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);

        // Idempotent repeat save on OCR_ERROR v2 returns exact same analysis_record_id
        var repeatV2 = postSave(sessionId, "v2", 1, admin1AToken, true);
        assertThat(repeatV2.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(repeatV2.body()).path("analysis_record_id").asLong()).isEqualTo(analysisId2);
        assertThat(analysisStore).hasSize(2);

        // 3) Simulate Spring restart: memory session gone -> latest=204 & GET /sessions/{id}=404,
        //    YET GET /sessions/{id}/records STILL queries real DB and returns BOTH normal + OCR_ERROR history!
        try (ConfigurableApplicationContext restarted = bootApp(5000)) {
            wireRepositoryMocks(restarted);
            String restartedOrigin = "http://127.0.0.1:" + restarted.getEnvironment().getRequiredProperty("local.server.port");

            assertThat(getJsonAt(restartedOrigin, BASE + "/sessions/latest?branchId=1", admin1AToken, true).statusCode())
                    .isEqualTo(204);
            assertThat(getJsonAt(restartedOrigin, BASE + "/sessions/" + sessionId, admin1AToken, true).statusCode())
                    .isEqualTo(404);

            // Other admin / other branch still denied (403) even on persisted DB records!
            assertThat(getJsonAt(restartedOrigin, BASE + "/sessions/" + sessionId + "/records", admin1BToken, true).statusCode())
                    .isEqualTo(403);
            assertThat(getJsonAt(restartedOrigin, BASE + "/sessions/" + sessionId + "/records", admin2Token, true).statusCode())
                    .isEqualTo(403);

            // Owner admin CAN still query saved DB records after restart!
            var recordsAfterRestart = getJsonAt(restartedOrigin, BASE + "/sessions/" + sessionId + "/records", admin1AToken, true);
            assertThat(recordsAfterRestart.statusCode()).isEqualTo(200);
            JsonNode recJson = jsonMapper.readTree(recordsAfterRestart.body());
            assertThat(recJson.path("total_count").asInt()).isEqualTo(2);
            assertThat(recJson.path("parking_record_count").asInt()).isEqualTo(1);
            assertThat(recJson.path("log_only_count").asInt()).isEqualTo(1);

            JsonNode r1 = recJson.path("records").get(0);
            assertThat(r1.path("analysis_vehicle_id").asString()).isEqualTo("v1");
            assertThat(r1.path("record_id").asLong()).isEqualTo(recordId1);
            assertThat(r1.path("vehicle_id").asLong()).isEqualTo(vehicleId1);
            assertThat(r1.path("plate_number").asString()).isEqualTo("12가3456");
            assertThat(r1.path("save_status").asString()).isEqualTo("SAVED");

            JsonNode r2 = recJson.path("records").get(1);
            assertThat(r2.path("analysis_vehicle_id").asString()).isEqualTo("v2");
            assertThat(r2.path("plate_number").isNull()).isTrue();
            assertThat(r2.path("ocr_status").asString()).isEqualTo("OCR_ERROR");
            assertThat(r2.path("record_id").isNull()).isTrue();
            assertThat(r2.path("save_status").asString()).isEqualTo("LOG_ONLY");

            // Existing GET /get_seats?zoneId=3 still shows seat301 OCCUPIED
            var seatsAfterRestart = getJsonAt(restartedOrigin, "/get_seats?zoneId=" + ZONE_3_ID, admin1AToken, true);
            assertThat(seatsAfterRestart.statusCode()).isEqualTo(200);
            assertThat(jsonMapper.readTree(seatsAfterRestart.body())).anySatisfy(seat -> {
                assertThat(seat.path("seatId").asLong()).isEqualTo(301L);
                assertThat(seat.path("occupancyStatus").asString()).isEqualTo("OCCUPIED");
            });
        }
    }

    @Test
    void cancelsRunningSessionIdempotentlyClosesBothPythonStreamsBlocksLateEventsAndSavesAndPreservesCommittedRecords()
            throws Exception {
        var bothStreamsOpen = new CountDownLatch(2);
        var v1Matched = new CountDownLatch(1);
        var plateClosed = new CountDownLatch(1);
        var parkingClosed = new CountDownLatch(1);
        var allowLateWrite = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            if (path.endsWith("/plate")) {
                writeLine(exchange, pyEvent(sessionId, "plate", 1, "plate_result", 0.5,
                        "{\"entry_order\":1,\"plate\":\"11가1111\",\"ocr_status\":\"OK\"}"));
                bothStreamsOpen.countDown();
                awaitLatch(allowLateWrite);
                try {
                    // Attempt to write delayed event & source_complete AFTER cancel!
                    writeLine(exchange, pyEvent(sessionId, "plate", 2, "plate_result", 2.0,
                            "{\"entry_order\":2,\"plate\":\"99하9999\",\"ocr_status\":\"OK\"}"));
                    writeLine(exchange, pyEvent(sessionId, "plate", 3, "source_complete", 2.5, "{}"));
                    byte[] flood = new byte[65536];
                    for (int i = 0; i < 64; i++) {
                        exchange.getResponseBody().write(flood);
                        exchange.getResponseBody().flush();
                    }
                } catch (IOException closed) {
                    plateClosed.countDown();
                }
            } else {
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 0.5,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":\"t1\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "parking_changed", 0.8,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                bothStreamsOpen.countDown();
                v1Matched.countDown();
                awaitLatch(allowLateWrite);
                try {
                    writeLine(exchange, pyEvent(sessionId, "parking", 3, "vehicle_entered", 2.0,
                            "{\"entry_order\":2,\"analysis_vehicle_id\":\"v2\",\"initial_track_id\":\"t2\"}"));
                    writeLine(exchange, pyEvent(sessionId, "parking", 4, "source_complete", 2.5, "{}"));
                    byte[] flood = new byte[65536];
                    for (int i = 0; i < 64; i++) {
                        exchange.getResponseBody().write(flood);
                        exchange.getResponseBody().flush();
                    }
                } catch (IOException closed) {
                    parkingClosed.countDown();
                }
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        assertThat(bothStreamsOpen.await(5, SECONDS)).isTrue();
        assertThat(v1Matched.await(5, SECONDS)).isTrue();

        // Wait briefly until v1 is matched in memory and commit v1 BEFORE cancel
        for (int i = 0; i < 40; i++) {
            JsonNode snap = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
            if (snap.path("vehicles").size() == 1
                    && "MATCHED".equals(snap.path("vehicles").get(0).path("match_status").asString())
                    && "PARKED".equals(snap.path("vehicles").get(0).path("parking_status").asString())) {
                break;
            }
            Thread.sleep(50);
        }
        var committedBeforeCancel = postSave(sessionId, "v1", 1, admin1AToken, true);
        assertThat(committedBeforeCancel.statusCode()).isEqualTo(200);
        long committedRecordId = jsonMapper.readTree(committedBeforeCancel.body()).path("record_id").asLong();

        // Other admin cannot cancel -> 403
        assertThat(postCancel(sessionId, admin1BToken, true).statusCode()).isEqualTo(403);
        assertThat(postCancel(sessionId, admin2Token, true).statusCode()).isEqualTo(403);

        // Cancel session -> 200 CANCELED
        var cancel1 = postCancel(sessionId, admin1AToken, true);
        assertThat(cancel1.statusCode()).isEqualTo(200);
        JsonNode c1Json = jsonMapper.readTree(cancel1.body());
        assertThat(c1Json.path("status").asString()).isEqualTo("CANCELED");
        assertThat(c1Json.path("canceled").asBoolean()).isTrue();

        // Idempotent repeat cancel -> 200 CANCELED
        var cancel2 = postCancel(sessionId, admin1AToken, true);
        assertThat(cancel2.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(cancel2.body()).path("status").asString()).isEqualTo("CANCELED");

        // Trigger delayed writes on both mock Python streams -> both sockets closed & late events ignored!
        allowLateWrite.countDown();
        assertThat(plateClosed.await(5, SECONDS)).isTrue();
        assertThat(parkingClosed.await(5, SECONDS)).isTrue();

        // Wait briefly and verify status NEVER flipped from CANCELED and v2 was NEVER added!
        Thread.sleep(150);
        JsonNode canceledSnap = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
        assertThat(canceledSnap.path("status").asString()).isEqualTo("CANCELED");
        assertThat(canceledSnap.path("vehicles")).hasSize(1);
        assertThat(canceledSnap.path("plate_queue_size").asInt()).isEqualTo(0);
        assertThat(canceledSnap.path("vehicle_queue_size").asInt()).isEqualTo(0);

        // Save on canceled session is blocked -> 409 ANALYSIS_CANCELED
        var blockedSave = postSave(sessionId, "v1", 1, admin1AToken, true);
        assertThat(blockedSave.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(blockedSave.body()).path("code").asString()).isEqualTo("ANALYSIS_CANCELED");

        // latest must NOT restore canceled session -> 204
        assertThat(getJson(BASE + "/sessions/latest?branchId=1", admin1AToken, true).statusCode()).isEqualTo(204);

        // Already-committed DB record was NOT deleted by cancel!
        assertThat(recordStore).containsKey(committedRecordId);
        assertThat(seat301.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);

        // A brand-new session can start immediately with a new session_id!
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sid = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            String src = path.endsWith("/plate") ? "plate" : "parking";
            writeLine(exchange, pyEvent(sid, src, 1, "source_complete", 0.2, "{}"));
        };
        String newSessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        assertThat(newSessionId).isNotEqualTo(sessionId);
        readAllEvents(newSessionId, 0, admin1AToken, true);
    }

    @Test
    void enforcesVersionConflictSeatConflictInactiveAndOtherZoneChecksAndCommitFailureIsolation() throws Exception {
        // Pre-seed seat302 occupied by another vehicle and seat303 occupied with unclear owner
        VehicleEntity otherVehicle = new VehicleEntity("88하8888", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(otherVehicle, "vehicleId", 2L);
        vehicleStore.put(2L, otherVehicle);
        recordStore.put(60L, ParkingRecordEntity.builder()
                .recordId(60L).branch(branch1).vehicle(otherVehicle).seat(seat302)
                .entryTime(LocalDateTime.now().minusMinutes(20)).status(RecordStatus.PARKED).build());
        seat302.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.now().minusMinutes(20));
        seat303.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.now().minusMinutes(5));

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            if (path.endsWith("/plate")) {
                writeLine(exchange, pyEvent(sessionId, "plate", 1, "plate_result", 0.5,
                        "{\"entry_order\":1,\"plate\":\"11가1111\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 2, "plate_result", 0.8,
                        "{\"entry_order\":2,\"plate\":\"22나2222\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 3, "plate_result", 1.1,
                        "{\"entry_order\":3,\"plate\":\"33다3333\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 4, "plate_result", 1.4,
                        "{\"entry_order\":4,\"plate\":\"44라4444\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 5, "plate_result", 1.7,
                        "{\"entry_order\":5,\"plate\":\"55마5555\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 6, "source_complete", 2.0, "{}"));
            } else {
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 0.5,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":\"t1\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "vehicle_entered", 0.8,
                        "{\"entry_order\":2,\"analysis_vehicle_id\":\"v2\",\"initial_track_id\":\"t2\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 3, "vehicle_entered", 1.1,
                        "{\"entry_order\":3,\"analysis_vehicle_id\":\"v3\",\"initial_track_id\":\"t3\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 4, "vehicle_entered", 1.4,
                        "{\"entry_order\":4,\"analysis_vehicle_id\":\"v4\",\"initial_track_id\":\"t4\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 5, "vehicle_entered", 1.7,
                        "{\"entry_order\":5,\"analysis_vehicle_id\":\"v5\",\"initial_track_id\":\"t5\"}"));
                // v1 at seat302 (other vehicle) version 2
                writeLine(exchange, pyEvent(sessionId, "parking", 6, "parking_changed", 2.0,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":1,\"parking_status\":\"NOT_PARKED\",\"seat_ids\":[],\"seat_nos\":[]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 7, "parking_changed", 2.2,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":2,\"parking_status\":\"PARKED\",\"seat_ids\":[302],\"seat_nos\":[\"A-02\"]}"));
                // v2 at seat303 (unclear OCCUPIED)
                writeLine(exchange, pyEvent(sessionId, "parking", 8, "parking_changed", 2.3,
                        "{\"analysis_vehicle_id\":\"v2\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[303],\"seat_nos\":[\"A-03\"]}"));
                // v3 inactive seat304
                writeLine(exchange, pyEvent(sessionId, "parking", 9, "parking_changed", 2.4,
                        "{\"analysis_vehicle_id\":\"v3\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[304],\"seat_nos\":[\"A-04\"]}"));
                // v4 other zone seat401
                writeLine(exchange, pyEvent(sessionId, "parking", 10, "parking_changed", 2.5,
                        "{\"analysis_vehicle_id\":\"v4\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[401],\"seat_nos\":[\"B-01\"]}"));
                // v5 valid seat301
                writeLine(exchange, pyEvent(sessionId, "parking", 11, "parking_changed", 2.6,
                        "{\"analysis_vehicle_id\":\"v5\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 12, "source_complete", 3.0, "{}"));
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        readAllEvents(sessionId, 0, admin1AToken, true);

        // Stale version -> 409 STALE_VEHICLE_VERSION
        assertThat(postSave(sessionId, "v1", 1, admin1AToken, true).statusCode()).isEqualTo(409);
        // Other car seat conflict -> 409 SEAT_CONFLICT
        assertThat(postSave(sessionId, "v1", 2, admin1AToken, true).statusCode()).isEqualTo(409);
        // Unclear occupied seat conflict -> 409 SEAT_CONFLICT
        assertThat(postSave(sessionId, "v2", 1, admin1AToken, true).statusCode()).isEqualTo(409);
        // Inactive seat -> 422
        assertThat(postSave(sessionId, "v3", 1, admin1AToken, true).statusCode()).isEqualTo(422);
        // Other zone seat -> 422
        assertThat(postSave(sessionId, "v4", 1, admin1AToken, true).statusCode()).isEqualTo(422);

        // Commit failure on v5 -> must NOT return 200 and must NOT mark memory saved!
        txManager.failAllCommits();
        assertThat(postSave(sessionId, "v5", 1, admin1AToken, true).statusCode()).isGreaterThanOrEqualTo(500);
        JsonNode snapAfterFail = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
        assertThat(snapAfterFail.path("vehicles")).anySatisfy(v -> {
            if ("v5".equals(v.path("analysis_vehicle_id").asString())) {
                assertThat(v.path("saved_version").isNull()).isTrue();
                assertThat(v.path("save_status").asString()).isNotIn("SAVED", "UPDATED");
            }
        });

        // Recover commit manager -> saving v5 now succeeds (previous failure didn't poison session!)
        txManager.reset();
        seat301.updateOccupancy(OccupancyStatus.EMPTY, null);
        recordStore.entrySet().removeIf(e -> !e.getKey().equals(60L));
        analysisStore.clear();

        // Pre-seed v5 open record at seat401OtherZone -> moving releases old seat and preserves entryTime/fee
        VehicleEntity v5Entity = new VehicleEntity("55마5555", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(v5Entity, "vehicleId", 5L);
        vehicleStore.put(5L, v5Entity);
        LocalDateTime origEntry = LocalDateTime.of(2026, 12, 23, 9, 0, 0);
        recordStore.put(70L, ParkingRecordEntity.builder()
                .recordId(70L).branch(branch1).vehicle(v5Entity).seat(seat401OtherZone)
                .entryTime(origEntry).status(RecordStatus.PARKED)
                .feeAmount(1000).paymentState(PaymentState.UNPAID).build());
        seat401OtherZone.updateOccupancy(OccupancyStatus.OCCUPIED, origEntry);

        var v5Save = postSave(sessionId, "v5", 1, admin1AToken, true);
        assertThat(v5Save.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(v5Save.body()).path("save_status").asString()).isEqualTo("UPDATED");
        assertThat(seat401OtherZone.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(seat301.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(recordStore.get(70L).getEntryTime()).isEqualTo(origEntry);
        assertThat(recordStore.get(70L).getFeeAmount()).isEqualTo(1000);
    }

    @Test
    void verifiesParallelSimultaneousStartDuplicate409DisconnectIsolationAndTruncation409() throws Exception {
        // 1) Parallel simultaneous start (CountDownLatch(2)) + 409 duplicate while running
        var bothArrived = new CountDownLatch(2);
        var releaseStreams = new CountDownLatch(1);
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            bothArrived.countDown();
            awaitLatch(bothArrived);
            awaitLatch(releaseStreams);
            startNdjson(exchange);
            String src = path.endsWith("/plate") ? "plate" : "parking";
            writeLine(exchange, pyEvent(sessionId, src, 1, "source_complete", 0.5, "{}"));
        };

        String parallelId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        assertThat(bothArrived.await(5, SECONDS)).isTrue();

        // Duplicate start while running -> 409 ANALYSIS_ALREADY_RUNNING with active session_id
        var dup = postSession(admin1AToken, true, ZONE_3_ID, "geometry", "parallel", false);
        assertThat(dup.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(dup.body()).path("session_id").asString()).isEqualTo(parallelId);

        // Drop subscriber socket early -> background analysis still finishes!
        URI serverUri = URI.create(origin);
        try (Socket socket = new Socket(serverUri.getHost(), serverUri.getPort())) {
            socket.setSoTimeout(5000);
            socket.setSoLinger(true, 0);
            String req = "GET " + BASE + "/sessions/" + parallelId + "/events?after=0 HTTP/1.1\r\n"
                    + "Host: " + serverUri.getAuthority() + "\r\n"
                    + "Cookie: " + AuthCookie.NAME + "=" + admin1AToken + "\r\n\r\n";
            socket.getOutputStream().write(req.getBytes(ISO_8859_1));
            socket.getOutputStream().flush();
            var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
            assertThat(reader.readLine()).startsWith("HTTP/1.1 200");
            String line;
            do {
                line = reader.readLine();
                assertThat(line).isNotNull();
            } while (!line.contains("\"session_started\""));
        }
        releaseStreams.countDown();
        List<JsonNode> replayed = readAllEvents(parallelId, 0, admin1AToken, true);
        assertThat(replayed.get(replayed.size() - 1).path("data").path("status").asString()).isEqualTo("COMPLETED");

        // 2) Buffer truncation returns 409 EVENT_HISTORY_TRUNCATED
        try (ConfigurableApplicationContext smallApp = bootApp(2)) {
            wireRepositoryMocks(smallApp);
            String smallOrigin = "http://127.0.0.1:" + smallApp.getEnvironment().getRequiredProperty("local.server.port");
            pythonHandler = exchange -> {
                String path = exchange.getRequestURI().getPath();
                String sid = extractFormField(lastRequestBodyFor(path), "session_id");
                startNdjson(exchange);
                String src = path.endsWith("/plate") ? "plate" : "parking";
                writeLine(exchange, pyEvent(sid, src, 1, "source_complete", 0.5, "{}"));
            };
            var accepted = postSessionAt(smallOrigin, admin1AToken, true, ZONE_3_ID, "geometry", "parallel", false);
            String sid = jsonMapper.readTree(accepted.body()).path("session_id").asString();
            for (int i = 0; i < 40; i++) {
                JsonNode s = jsonMapper.readTree(getJsonAt(smallOrigin, BASE + "/sessions/" + sid, admin1AToken, true).body());
                if ("COMPLETED".equals(s.path("status").asString())) {
                    break;
                }
                Thread.sleep(50);
            }
            var trunc = getRawAt(smallOrigin, BASE + "/sessions/" + sid + "/events?after=0", admin1AToken, true);
            assertThat(trunc.statusCode()).isEqualTo(409);
            assertThat(jsonMapper.readTree(new String(trunc.body().readAllBytes(), UTF_8)).path("code").asString())
                    .isEqualTo("EVENT_HISTORY_TRUNCATED");
        }
    }

    @Test
    void matchesThreePlatesAndThreeCarSegVehiclesOnceEachInOrderAndAppliesFollowUpSeatUpdatesToSameVehicle()
            throws Exception {
        // car_seg는 Python 내부 차량 탐지 모델이며 Spring parkingEngine 계약은 geometry|slot만 허용한다.
        var invalidEngine = postSession(admin1AToken, true, ZONE_3_ID, "car_seg", "parallel", false);
        assertThat(invalidEngine.statusCode()).isEqualTo(400);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            if (path.endsWith("/plate")) {
                writeLine(exchange, pyEvent(sessionId, "plate", 1, "plate_result", 2.1,
                        "{\"entry_order\":1,\"plate\":\"11가1111\",\"ocr_status\":\"OK\",\"votes\":3,\"ocr_runs\":3}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 2, "plate_result", 6.2,
                        "{\"entry_order\":2,\"plate\":\"22나2222\",\"ocr_status\":\"OK\",\"votes\":3,\"ocr_runs\":3}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 3, "plate_result", 10.4,
                        "{\"entry_order\":3,\"plate\":\"33다3333\",\"ocr_status\":\"OK\",\"votes\":3,\"ocr_runs\":3}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 4, "source_complete", 16.0,
                        "{\"total_vehicles\":3,\"results\":[{\"entry_order\":1,\"plate\":\"11가1111\"}]}"));
            } else {
                // 실제 Python car_seg/ByteTrack 계약 그대로 정수 initial_track_id(1,2,3) 및 7·11·15초 진입 송신
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 7.0,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v-1\",\"initial_track_id\":1,\"first_seen_sec\":6.4,\"observed_sec\":0.6}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "parking_changed", 8.0,
                        "{\"analysis_vehicle_id\":\"v-1\",\"version\":1,\"parking_status\":\"NOT_PARKED\",\"seat_ids\":[],\"seat_nos\":[]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 3, "parking_changed", 9.5,
                        "{\"analysis_vehicle_id\":\"v-1\",\"version\":2,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 4, "vehicle_entered", 11.0,
                        "{\"entry_order\":2,\"analysis_vehicle_id\":\"v-2\",\"initial_track_id\":2,\"first_seen_sec\":10.4,\"observed_sec\":0.6}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 5, "parking_changed", 12.5,
                        "{\"analysis_vehicle_id\":\"v-2\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[302],\"seat_nos\":[\"A-02\"]}"));
                // v-1 후속 주차면 변경(version 3): 같은 차량(v-1)의 좌석만 갱신되고 번호판 재소비/중복 매칭 금지
                writeLine(exchange, pyEvent(sessionId, "parking", 6, "parking_changed", 13.0,
                        "{\"analysis_vehicle_id\":\"v-1\",\"version\":3,\"parking_status\":\"PARKED\",\"seat_ids\":[303],\"seat_nos\":[\"A-03\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 7, "vehicle_entered", 15.0,
                        "{\"entry_order\":3,\"analysis_vehicle_id\":\"v-3\",\"initial_track_id\":3,\"first_seen_sec\":14.4,\"observed_sec\":0.6}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 8, "parking_changed", 16.5,
                        "{\"analysis_vehicle_id\":\"v-3\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 9, "source_complete", 17.0,
                        "{\"parking_engine\":\"geometry\",\"vehicles\":[{\"analysis_vehicle_id\":\"v-1\"},{\"analysis_vehicle_id\":\"v-2\"},{\"analysis_vehicle_id\":\"v-3\"}]}"));
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "parallel", false);
        List<JsonNode> events = readAllEvents(sessionId, 0, admin1AToken, true);
        assertThat(events.get(events.size() - 1).path("data").path("status").asString()).isEqualTo("COMPLETED");

        // Python parking 요청의 parking_engine은 geometry로 유지됨
        CapturedPythonRequest parkingReq = pythonRequests.stream()
                .filter(r -> r.path().endsWith("/parking")).findFirst().orElseThrow();
        assertThat(extractFormField(parkingReq.body(), "parking_engine")).isEqualTo("geometry");

        // 정확히 3건만 MATCHED (후속 parking_changed 및 source_complete로 중복 매칭 없음)
        List<JsonNode> matchedEvents = events.stream()
                .filter(e -> "match_result".equals(e.path("type").asString())
                        && "MATCHED".equals(e.path("data").path("match_status").asString()))
                .toList();
        assertThat(matchedEvents).hasSize(3);

        JsonNode snap = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
        assertThat(snap.path("plates")).hasSize(3);
        assertThat(snap.path("vehicles")).hasSize(3);
        assertThat(snap.path("plate_queue_size").asInt()).isEqualTo(0);
        assertThat(snap.path("vehicle_queue_size").asInt()).isEqualTo(0);

        JsonNode v1 = snap.path("vehicles").get(0);
        assertThat(v1.path("analysis_vehicle_id").asString()).isEqualTo("v-1");
        assertThat(v1.path("initial_track_id").asString()).isEqualTo("1");
        assertThat(v1.path("plate").asString()).isEqualTo("11가1111");
        assertThat(v1.path("match_status").asString()).isEqualTo("MATCHED");
        assertThat(v1.path("parking_status").asString()).isEqualTo("PARKED");
        assertThat(v1.path("version").asInt()).isEqualTo(3);
        assertThat(v1.path("seat_ids").toString()).isEqualTo("[303]");
        assertThat(v1.path("seat_nos").toString()).isEqualTo("[\"A-03\"]");

        JsonNode v2 = snap.path("vehicles").get(1);
        assertThat(v2.path("analysis_vehicle_id").asString()).isEqualTo("v-2");
        assertThat(v2.path("initial_track_id").asString()).isEqualTo("2");
        assertThat(v2.path("plate").asString()).isEqualTo("22나2222");
        assertThat(v2.path("version").asInt()).isEqualTo(1);
        assertThat(v2.path("seat_ids").toString()).isEqualTo("[302]");

        JsonNode v3 = snap.path("vehicles").get(2);
        assertThat(v3.path("analysis_vehicle_id").asString()).isEqualTo("v-3");
        assertThat(v3.path("initial_track_id").asString()).isEqualTo("3");
        assertThat(v3.path("plate").asString()).isEqualTo("33다3333");
        assertThat(v3.path("version").asInt()).isEqualTo(1);
        assertThat(v3.path("seat_ids").toString()).isEqualTo("[301]");
        // A later parking update must move both current vehicle link and the open record.
        assertThat(recordStore.values()).allSatisfy(record -> {
            assertThat(record.getVehicle().getSeat()).isSameAs(record.getSeat());
            assertThat(record.getSeat().getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        });
    }

    @Test
    void validatesAnalysisOptionsPassesSeparatePlateAndParkingJsonAndIsolatesConcurrentSessions() throws Exception {
        // 1) Invalid vehicleRetentionSec -> 400
        for (String bad : List.of("0", "1.19", "3.01", "-1.2", "NaN", "Infinity", "-Infinity", "abc", "1.5d")) {
            var res = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                    bad, null, null, null);
            assertThat(res.statusCode()).as("retention=%s", bad).isEqualTo(400);
        }
        // 2) Invalid plateFrameStep -> 400
        for (String bad : List.of("0", "-1", "31", "2.5", "abc", "NaN")) {
            var res = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                    null, bad, null, null);
            assertThat(res.statusCode()).as("plateFrameStep=%s", bad).isEqualTo(400);
        }
        // 3) Invalid plateLostFrames -> 400
        for (String bad : List.of("0", "-5", "121", "15.5", "abc")) {
            var res = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                    null, null, bad, null);
            assertThat(res.statusCode()).as("plateLostFrames=%s", bad).isEqualTo(400);
        }
        // 4) Invalid plateMaxOcrRuns -> 400
        for (String bad : List.of("0", "-1", "61", "12.5", "xyz")) {
            var res = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                    null, null, null, bad);
            assertThat(res.statusCode()).as("plateMaxOcrRuns=%s", bad).isEqualTo(400);
        }
        assertThat(pythonRequests).isEmpty();

        // 5) Omitted/blank options -> server applies exact defaults (1.2, 2, 15, 12)
        pythonHandler = exchange -> {
            String body = currentRequestBody.get();
            String sid = extractFormField(body, "session_id");
            String src = exchange.getRequestURI().getPath().endsWith("/plate") ? "plate" : "parking";
            startNdjson(exchange);
            writeLine(exchange, pyEvent(sid, src, 1, "source_complete", 0.2, "{}"));
        };

        var defaultResp = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                "   ", "", "", "");
        assertThat(defaultResp.statusCode()).isEqualTo(202);
        JsonNode defaultAccepted = jsonMapper.readTree(defaultResp.body());
        String defaultSid = defaultAccepted.path("session_id").asString();
        assertThat(defaultAccepted.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(1.2);
        assertThat(defaultAccepted.path("analysisOptions").path("plateFrameStep").asInt()).isEqualTo(2);
        assertThat(defaultAccepted.path("analysisOptions").path("plateLostFrames").asInt()).isEqualTo(15);
        assertThat(defaultAccepted.path("analysisOptions").path("plateMaxOcrRuns").asInt()).isEqualTo(12);
        readAllEvents(defaultSid, 0, admin1AToken, true);

        JsonNode defaultPlateOpts = jsonMapper.readTree(extractFormField(lastRequestBodyFor("/wook-analysis/v2/plate"), "options"));
        assertThat(defaultPlateOpts.path("plate_frame_step").asInt()).isEqualTo(2);
        assertThat(defaultPlateOpts.path("plate_lost_frames").asInt()).isEqualTo(15);
        assertThat(defaultPlateOpts.path("max_ocr_runs").asInt()).isEqualTo(12);
        assertThat(defaultPlateOpts.path("track_interval_sec").asDouble()).isEqualTo(0.25);
        assertThat(defaultPlateOpts.path("ocr_interval_sec").asDouble()).isEqualTo(0.3);
        assertThat(defaultPlateOpts.has("relink_limit_sec")).isFalse();

        JsonNode defaultParkingOpts = jsonMapper.readTree(extractFormField(lastRequestBodyFor("/wook-analysis/v2/parking"), "options"));
        assertThat(defaultParkingOpts.path("relink_limit_sec").asDouble()).isEqualTo(1.2);
        assertThat(defaultParkingOpts.path("track_buffer_sec").asDouble()).isEqualTo(1.2);
        assertThat(defaultParkingOpts.path("stop_confirm_sec").asDouble()).isEqualTo(2.0);
        assertThat(defaultParkingOpts.path("parking_confirm_sec").asDouble()).isEqualTo(2.0);
        // Plate frame options MUST NOT be applied to parking video options!
        assertThat(defaultParkingOpts.has("plate_frame_step")).isFalse();
        assertThat(defaultParkingOpts.has("plate_lost_frames")).isFalse();
        assertThat(defaultParkingOpts.has("max_ocr_runs")).isFalse();

        // 6) Concurrent session isolation: admin1A (1.2, 2, 15, 12) vs admin1B (2.4, 5, 40, 20)
        pythonRequests.clear();
        var allFourArrived = new CountDownLatch(4);
        var releaseAll = new CountDownLatch(1);
        Map<String, JsonNode> plateOptsBySid = new ConcurrentHashMap<>();
        Map<String, JsonNode> parkingOptsBySid = new ConcurrentHashMap<>();

        pythonHandler = exchange -> {
            String body = currentRequestBody.get();
            String sid = extractFormField(body, "session_id");
            JsonNode opts = jsonMapper.readTree(extractFormField(body, "options"));
            String src = exchange.getRequestURI().getPath().endsWith("/plate") ? "plate" : "parking";
            if ("plate".equals(src)) {
                plateOptsBySid.put(sid, opts);
            } else {
                parkingOptsBySid.put(sid, opts);
            }
            allFourArrived.countDown();
            awaitLatch(releaseAll);
            startNdjson(exchange);
            writeLine(exchange, pyEvent(sid, src, 1, "source_complete", 0.3, "{}"));
        };

        var respA = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                "1.2", "2", "15", "12");
        var respB = postSessionWithOptions(admin1BToken, ZONE_3_ID, "slot", "parallel", false,
                "2.4", "5", "40", "20");
        assertThat(respA.statusCode()).isEqualTo(202);
        assertThat(respB.statusCode()).isEqualTo(202);
        String sidA = jsonMapper.readTree(respA.body()).path("session_id").asString();
        String sidB = jsonMapper.readTree(respB.body()).path("session_id").asString();

        assertThat(allFourArrived.await(5, SECONDS)).isTrue();
        releaseAll.countDown();

        readAllEvents(sidA, 0, admin1AToken, true);
        readAllEvents(sidB, 0, admin1BToken, true);

        assertThat(parkingOptsBySid.get(sidA).path("relink_limit_sec").asDouble()).isEqualTo(1.2);
        assertThat(parkingOptsBySid.get(sidA).path("track_buffer_sec").asDouble()).isEqualTo(1.2);
        assertThat(plateOptsBySid.get(sidA).path("plate_frame_step").asInt()).isEqualTo(2);
        assertThat(plateOptsBySid.get(sidA).path("plate_lost_frames").asInt()).isEqualTo(15);
        assertThat(plateOptsBySid.get(sidA).path("max_ocr_runs").asInt()).isEqualTo(12);

        assertThat(parkingOptsBySid.get(sidB).path("relink_limit_sec").asDouble()).isEqualTo(2.4);
        assertThat(parkingOptsBySid.get(sidB).path("track_buffer_sec").asDouble()).isEqualTo(2.4);
        assertThat(plateOptsBySid.get(sidB).path("plate_frame_step").asInt()).isEqualTo(5);
        assertThat(plateOptsBySid.get(sidB).path("plate_lost_frames").asInt()).isEqualTo(40);
        assertThat(plateOptsBySid.get(sidB).path("max_ocr_runs").asInt()).isEqualTo(20);

        JsonNode snapA = jsonMapper.readTree(getJson(BASE + "/sessions/" + sidA, admin1AToken, true).body());
        JsonNode snapB = jsonMapper.readTree(getJson(BASE + "/sessions/" + sidB, admin1BToken, true).body());
        assertThat(snapA.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(1.2);
        assertThat(snapB.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.4);
        assertThat(snapB.path("analysisOptions").path("plateFrameStep").asInt()).isEqualTo(5);
        assertThat(snapB.path("analysisOptions").path("plateLostFrames").asInt()).isEqualTo(40);
        assertThat(snapB.path("analysisOptions").path("plateMaxOcrRuns").asInt()).isEqualTo(20);
    }

    @Test
    void completesWithoutAnySubscriberDeduplicatesReplayedEventsAndKeepsManualModeFreeOfAutoDbWrites()
            throws Exception {
        var bothDone = new CountDownLatch(2);
        pythonHandler = exchange -> {
            String body = currentRequestBody.get();
            String sid = extractFormField(body, "session_id");
            String path = exchange.getRequestURI().getPath();
            startNdjson(exchange);
            if (path.endsWith("/plate")) {
                writeLine(exchange, pyEvent(sid, "plate", 1, "plate_result", 1.1,
                        "{\"detection_id\":\"d1\",\"entry_order\":1,\"plate\":\"12가3456\",\"ocr_status\":\"OK\"}"));
                // Duplicate plate_result with new seq -> must NOT appear twice in eventLog or plates!
                writeLine(exchange, pyEvent(sid, "plate", 2, "plate_result", 1.2,
                        "{\"detection_id\":\"d1\",\"entry_order\":1,\"plate\":\"12가3456\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sid, "plate", 3, "source_complete", 2.0, "{}"));
            } else {
                writeLine(exchange, pyEvent(sid, "parking", 1, "vehicle_entered", 1.3,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":1}"));
                // Duplicate vehicle_entered with new seq -> must NOT appear twice in eventLog or vehicles!
                writeLine(exchange, pyEvent(sid, "parking", 2, "vehicle_entered", 1.4,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"v1\",\"initial_track_id\":1}"));
                writeLine(exchange, pyEvent(sid, "parking", 3, "parking_changed", 2.1,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":2,\"parking_status\":\"PARKED\",\"seat_ids\":[301],\"seat_nos\":[\"A-01\"]}"));
                // Stale parking_changed version=1 -> must NOT appear in eventLog!
                writeLine(exchange, pyEvent(sid, "parking", 4, "parking_changed", 1.9,
                        "{\"analysis_vehicle_id\":\"v1\",\"version\":1,\"parking_status\":\"NOT_PARKED\",\"seat_ids\":[],\"seat_nos\":[]}"));
                writeLine(exchange, pyEvent(sid, "parking", 5, "source_complete", 2.5, "{}"));
            }
            bothDone.countDown();
        };

        // Start session with persist=false and DO NOT connect any SSE/NDJSON subscriber during execution
        var accepted = postSessionWithOptions(admin1AToken, ZONE_3_ID, "geometry", "parallel", false,
                "3.0", "3", "20", "15");
        assertThat(accepted.statusCode()).isEqualTo(202);
        String sid = jsonMapper.readTree(accepted.body()).path("session_id").asString();
        assertThat(bothDone.await(5, SECONDS)).isTrue();

        // Restore via GET /sessions/latest?branchId=1 after completion
        JsonNode latest = null;
        for (int i = 0; i < 40; i++) {
            var res = getJson(BASE + "/sessions/latest?branchId=1", admin1AToken, true);
            if (res.statusCode() == 200) {
                JsonNode candidate = jsonMapper.readTree(res.body());
                if ("COMPLETED".equals(candidate.path("status").asString())) {
                    latest = candidate;
                    break;
                }
            }
            Thread.sleep(30);
        }
        assertThat(latest).isNotNull();
        assertThat(latest.path("session_id").asString()).isEqualTo(sid);
        assertThat(latest.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(3.0);
        assertThat(latest.path("vehicles")).hasSize(1);
        assertThat(latest.path("plates")).hasSize(1);

        // Replay full event stream after completion -> NO duplicate vehicle_entered, plate_result, or stale parking_changed!
        List<JsonNode> replayed = readAllEvents(sid, 0, admin1AToken, true);
        assertThat(replayed.stream().filter(e -> "plate_result".equals(e.path("type").asString())).count()).isEqualTo(1);
        assertThat(replayed.stream().filter(e -> "vehicle_entered".equals(e.path("type").asString())).count()).isEqualTo(1);
        assertThat(replayed.stream().filter(e -> "parking_changed".equals(e.path("type").asString())).count()).isEqualTo(1);

        // Reconnecting with after=last_event_seq returns 0 duplicate events
        long lastSeq = latest.path("last_event_seq").asLong();
        List<JsonNode> afterLast = readAllEvents(sid, lastSeq, admin1AToken, true);
        assertThat(afterLast).isEmpty();

        // No operational DB writes before manual save; /records returns 0 persisted rows
        assertThat(vehicleStore).isEmpty();
        assertThat(recordStore).isEmpty();
        assertThat(analysisStore).isEmpty();
        assertThat(seat301.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        JsonNode preSaveRecords = jsonMapper.readTree(getJson(BASE + "/sessions/" + sid + "/records", admin1AToken, true).body());
        assertThat(preSaveRecords.path("total_count").asInt()).isEqualTo(0);
    }

    @Test
    void propagatesOptionalConfidenceAcrossEventsSnapshotsAndRecordsWithoutAlteringMatchingOrSavePolicy()
            throws Exception {
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractFormField(lastRequestBodyFor(path), "session_id");
            startNdjson(exchange);
            if (path.endsWith("/plate")) {
                // v1: plate_detection + ocr_vote_agreement만 존재 (vehicle_detection은 parking 측에서 병합)
                writeLine(exchange, pyEvent(sessionId, "plate", 1, "plate_result", 0.5,
                        "{\"detection_id\":\"det-c1\",\"entry_order\":1,\"plate\":\"12가3456\",\"ocr_status\":\"OK\","
                                + "\"confidence\":{\"vehicle_detection\":null,\"plate_detection\":0.88,\"ocr_vote_agreement\":0.75}}"));
                // v2: 과거 Python 응답처럼 confidence 필드 자체가 없음 -> null 유지, 기존 매칭·저장 정상
                writeLine(exchange, pyEvent(sessionId, "plate", 2, "plate_result", 0.9,
                        "{\"detection_id\":\"det-c2\",\"entry_order\":2,\"plate\":\"34나5678\",\"ocr_status\":\"OK\"}"));
                // v3: OCR 실패 + 범위 초과(1.5) 신뢰도는 null로 정규화되고 유효 값(0.62)만 보존
                writeLine(exchange, pyEvent(sessionId, "plate", 3, "plate_result", 1.3,
                        "{\"detection_id\":\"det-c3\",\"entry_order\":3,\"plate\":null,\"ocr_status\":\"OCR_ERROR\","
                                + "\"confidence\":{\"plate_detection\":0.62,\"ocr_vote_agreement\":1.5}}"));
                writeLine(exchange, pyEvent(sessionId, "plate", 4, "source_complete", 1.5, "{}"));
            } else {
                writeLine(exchange, pyEvent(sessionId, "parking", 1, "vehicle_entered", 0.6,
                        "{\"entry_order\":1,\"analysis_vehicle_id\":\"vc1\",\"initial_track_id\":\"10\","
                                + "\"confidence\":{\"vehicle_detection\":0.91}}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 2, "parking_changed", 1.1,
                        "{\"analysis_vehicle_id\":\"vc1\",\"version\":1,\"parking_status\":\"PARKED\","
                                + "\"seat_ids\":[301],\"seat_nos\":[\"A-01\"],"
                                + "\"confidence\":{\"vehicle_detection\":0.94}}"));
                // v2: parking에도 confidence 없음 -> 전체 null
                writeLine(exchange, pyEvent(sessionId, "parking", 3, "vehicle_entered", 1.0,
                        "{\"entry_order\":2,\"analysis_vehicle_id\":\"vc2\",\"initial_track_id\":\"20\"}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 4, "parking_changed", 1.4,
                        "{\"analysis_vehicle_id\":\"vc2\",\"version\":1,\"parking_status\":\"PARKED\","
                                + "\"seat_ids\":[302],\"seat_nos\":[\"A-02\"]}"));
                // v3: 음수(-0.2) vehicle_detection -> null, plate_detection(0.62)만 보존
                writeLine(exchange, pyEvent(sessionId, "parking", 5, "vehicle_entered", 1.5,
                        "{\"entry_order\":3,\"analysis_vehicle_id\":\"vc3\",\"initial_track_id\":\"30\","
                                + "\"confidence\":{\"vehicle_detection\":-0.2}}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 6, "parking_changed", 1.8,
                        "{\"analysis_vehicle_id\":\"vc3\",\"version\":1,\"parking_status\":\"PARKED\","
                                + "\"seat_ids\":[303],\"seat_nos\":[\"A-03\"]}"));
                writeLine(exchange, pyEvent(sessionId, "parking", 7, "source_complete", 2.0, "{}"));
            }
        };

        String sessionId = startAndGetSessionId(ZONE_3_ID, "geometry", "sequential", false);
        List<JsonNode> events = readAllEvents(sessionId, 0, admin1AToken, true);
        assertThat(events.get(events.size() - 1).path("data").path("status").asString()).isEqualTo("COMPLETED");

        // match_result 이벤트에 식별자별 병합 신뢰도가 올바르게 전달되는지 검증
        List<JsonNode> confirmedMatches = events.stream()
                .filter(e -> "match_result".equals(e.path("type").asString())
                        && List.of("MATCHED", "OCR_ERROR").contains(e.path("data").path("match_status").asString()))
                .toList();
        assertThat(confirmedMatches).hasSize(3);

        JsonNode m1Conf = confirmedMatches.get(0).path("data").path("confidence");
        assertThat(m1Conf.path("vehicle_detection").asDouble()).isEqualTo(0.91);
        assertThat(m1Conf.path("plate_detection").asDouble()).isEqualTo(0.88);
        assertThat(m1Conf.path("ocr_vote_agreement").asDouble()).isEqualTo(0.75);

        assertThat(confirmedMatches.get(1).path("data").path("confidence").isNull()).isTrue();

        JsonNode m3Conf = confirmedMatches.get(2).path("data").path("confidence");
        assertThat(m3Conf.path("vehicle_detection").isNull()).isTrue();
        assertThat(m3Conf.path("plate_detection").asDouble()).isEqualTo(0.62);
        assertThat(m3Conf.path("ocr_vote_agreement").isNull()).isTrue();

        // 세션 스냅샷 검증: parking_changed의 vehicle_detection(0.94) 갱신까지 반영
        JsonNode snap = jsonMapper.readTree(getJson(BASE + "/sessions/" + sessionId, admin1AToken, true).body());
        assertThat(snap.path("plates")).hasSize(3);
        assertThat(snap.path("plates").get(0).path("confidence").path("plate_detection").asDouble()).isEqualTo(0.88);
        assertThat(snap.path("plates").get(0).path("confidence").path("ocr_vote_agreement").asDouble()).isEqualTo(0.75);
        assertThat(snap.path("plates").get(0).path("confidence").path("vehicle_detection").isNull()).isTrue();
        assertThat(snap.path("plates").get(1).path("confidence").isNull()).isTrue();

        JsonNode vc1 = snap.path("vehicles").get(0);
        assertThat(vc1.path("analysis_vehicle_id").asString()).isEqualTo("vc1");
        assertThat(vc1.path("confidence").path("vehicle_detection").asDouble()).isEqualTo(0.94);
        assertThat(vc1.path("confidence").path("plate_detection").asDouble()).isEqualTo(0.88);
        assertThat(vc1.path("confidence").path("ocr_vote_agreement").asDouble()).isEqualTo(0.75);

        JsonNode vc2 = snap.path("vehicles").get(1);
        assertThat(vc2.path("analysis_vehicle_id").asString()).isEqualTo("vc2");
        assertThat(vc2.path("confidence").isNull()).isTrue();

        JsonNode vc3 = snap.path("vehicles").get(2);
        assertThat(vc3.path("analysis_vehicle_id").asString()).isEqualTo("vc3");
        assertThat(vc3.path("confidence").path("vehicle_detection").isNull()).isTrue();
        assertThat(vc3.path("confidence").path("plate_detection").asDouble()).isEqualTo(0.62);
        assertThat(vc3.path("confidence").path("ocr_vote_agreement").isNull()).isTrue();

        // 기존 수동 저장 정책이 신뢰도 유무와 무관하게 그대로 동작하는지 검증 (vc1, vc2 모두 저장 성공)
        assertThat(postSave(sessionId, "vc1", 1, admin1AToken, true).statusCode()).isEqualTo(200);
        assertThat(postSave(sessionId, "vc2", 1, admin1AToken, true).statusCode()).isEqualTo(200);

        // 메모리 세션 유지 중 /records 조회 시 vc1은 신뢰도 포함, vc2는 null
        JsonNode liveRecords = jsonMapper.readTree(
                getJson(BASE + "/sessions/" + sessionId + "/records", admin1AToken, true).body());
        assertThat(liveRecords.path("records")).hasSize(2);
        assertThat(liveRecords.path("records").get(0).path("confidence").path("vehicle_detection").asDouble())
                .isEqualTo(0.94);
        assertThat(liveRecords.path("records").get(1).path("confidence").isNull()).isTrue();

        // 재시작 후 DB 복구 불가 과거 결과에서는 confidence를 만들어 내지 않고 null로 반환한다.
        try (ConfigurableApplicationContext restarted = bootApp(5000)) {
            wireRepositoryMocks(restarted);
            String restartedOrigin = "http://127.0.0.1:"
                    + restarted.getEnvironment().getRequiredProperty("local.server.port");
            JsonNode dbRecords = jsonMapper.readTree(
                    getJsonAt(restartedOrigin, BASE + "/sessions/" + sessionId + "/records", admin1AToken, true).body());
            assertThat(dbRecords.path("records")).hasSize(2);
            assertThat(dbRecords.path("records").get(0).path("confidence").isNull()).isTrue();
            assertThat(dbRecords.path("records").get(1).path("confidence").isNull()).isTrue();
        }
    }

    private String startAndGetSessionId(long zoneId, String engine, String execution, Boolean persist) throws Exception {
        var resp = postSession(admin1AToken, true, zoneId, engine, execution, persist);
        assertThat(resp.statusCode()).withFailMessage("body=%s", resp.body()).isEqualTo(202);
        return jsonMapper.readTree(resp.body()).path("session_id").asString();
    }

    private HttpResponse<String> postSession(
            String token, boolean useCookie, long zoneId, String engine, String execution, Boolean persist) throws Exception {
        return postSessionAt(origin, token, useCookie, zoneId, engine, execution, persist);
    }

    private HttpResponse<String> postSessionAt(
            String baseOrigin, String token, boolean useCookie, long zoneId, String engine, String execution, Boolean persist)
            throws Exception {
        byte[] body = buildMultipart(zoneId, engine, execution, persist, null, null, null, null);
        var builder = HttpRequest.newBuilder(URI.create(baseOrigin + BASE + "/sessions"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        applyAuth(builder, token, useCookie);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postSessionWithOptions(
            String token,
            long zoneId,
            String engine,
            String execution,
            Boolean persist,
            String vehicleRetentionSec,
            String plateFrameStep,
            String plateLostFrames,
            String plateMaxOcrRuns) throws Exception {
        byte[] body = buildMultipart(
                zoneId, engine, execution, persist,
                vehicleRetentionSec, plateFrameStep, plateLostFrames, plateMaxOcrRuns);
        var builder = HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        applyAuth(builder, token, true);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postCancel(String sessionId, String token, boolean useCookie) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sessionId + "/cancel"))
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.noBody());
        applyAuth(builder, token, useCookie);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postSave(
            String sessionId, String analysisVehicleId, int expectedVersion, String token, boolean useCookie)
            throws Exception {
        var builder = HttpRequest.newBuilder(
                URI.create(origin + BASE + "/sessions/" + sessionId + "/vehicles/" + analysisVehicleId + "/save"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString("{\"expected_version\":" + expectedVersion + "}", UTF_8));
        applyAuth(builder, token, useCookie);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> getJson(String path, String token, boolean useCookie) throws Exception {
        return getJsonAt(origin, path, token, useCookie);
    }

    private HttpResponse<String> getJsonAt(String baseOrigin, String path, String token, boolean useCookie) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(baseOrigin + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        applyAuth(builder, token, useCookie);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<InputStream> getRaw(String path, String token, boolean useCookie) throws Exception {
        return getRawAt(origin, path, token, useCookie);
    }

    private HttpResponse<InputStream> getRawAt(String baseOrigin, String path, String token, boolean useCookie) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(baseOrigin + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        applyAuth(builder, token, useCookie);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private List<JsonNode> readAllEvents(String sessionId, long after, String token, boolean useCookie) throws Exception {
        var resp = getRaw(BASE + "/sessions/" + sessionId + "/events?after=" + after, token, useCookie);
        assertThat(resp.statusCode()).isEqualTo(200);
        assertThat(resp.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .startsWith(MediaType.APPLICATION_NDJSON_VALUE);
        List<JsonNode> events = new ArrayList<>();
        long prevSeq = after;
        try (var reader = new BufferedReader(new InputStreamReader(resp.body(), UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode node = jsonMapper.readTree(line);
                long seq = node.path("event_seq").asLong();
                assertThat(seq).isGreaterThan(prevSeq);
                prevSeq = seq;
                events.add(node);
            }
        }
        return events;
    }

    private static void applyAuth(HttpRequest.Builder builder, String token, boolean useCookie) {
        if (token == null) {
            return;
        }
        if (useCookie) {
            builder.header("Cookie", AuthCookie.NAME + "=" + token);
        } else {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
    }

    private static byte[] buildMultipart(
            long zoneId,
            String engine,
            String execution,
            Boolean persist,
            String vehicleRetentionSec,
            String plateFrameStep,
            String plateLostFrames,
            String plateMaxOcrRuns) {
        StringBuilder sb = new StringBuilder();
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"plateVideo\"; filename=\"plate.mp4\"\r\n")
                .append("Content-Type: video/mp4\r\n\r\n")
                .append("FAKE_PLATE_VIDEO_BYTES\r\n")
                .append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"parkingVideo\"; filename=\"parking.mp4\"\r\n")
                .append("Content-Type: video/mp4\r\n\r\n")
                .append("FAKE_PARKING_VIDEO_BYTES\r\n")
                .append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"zoneId\"\r\n\r\n")
                .append(zoneId).append("\r\n")
                .append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"parkingEngine\"\r\n\r\n")
                .append(engine).append("\r\n")
                .append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"execution\"\r\n\r\n")
                .append(execution).append("\r\n");
        if (persist != null) {
            sb.append("--").append(BOUNDARY).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"persist\"\r\n\r\n")
                    .append(persist).append("\r\n");
        }
        if (vehicleRetentionSec != null) {
            sb.append("--").append(BOUNDARY).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"vehicleRetentionSec\"\r\n\r\n")
                    .append(vehicleRetentionSec).append("\r\n");
        }
        if (plateFrameStep != null) {
            sb.append("--").append(BOUNDARY).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"plateFrameStep\"\r\n\r\n")
                    .append(plateFrameStep).append("\r\n");
        }
        if (plateLostFrames != null) {
            sb.append("--").append(BOUNDARY).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"plateLostFrames\"\r\n\r\n")
                    .append(plateLostFrames).append("\r\n");
        }
        if (plateMaxOcrRuns != null) {
            sb.append("--").append(BOUNDARY).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"plateMaxOcrRuns\"\r\n\r\n")
                    .append(plateMaxOcrRuns).append("\r\n");
        }
        sb.append("--").append(BOUNDARY).append("--\r\n");
        return sb.toString().getBytes(UTF_8);
    }

    private String lastRequestBodyFor(String path) {
        CapturedPythonRequest match = null;
        for (CapturedPythonRequest r : pythonRequests) {
            if (r.path().equals(path)) {
                match = r;
            }
        }
        return match == null ? "" : match.body();
    }

    private static String extractFormField(String multipartBody, String fieldName) {
        Pattern p = Pattern.compile(
                "name=\"" + Pattern.quote(fieldName) + "\"[^\r\n]*\r\n(?:[^\r\n]+\r\n)*\r\n(.*?)\r\n--",
                Pattern.DOTALL);
        Matcher m = p.matcher(multipartBody);
        return m.find() ? m.group(1).trim() : "";
    }

    private static void startNdjson(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_NDJSON_VALUE);
        exchange.sendResponseHeaders(200, 0);
    }

    private static void awaitLatch(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(5, SECONDS)) {
                throw new IOException("Latch timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    private static void writeLine(HttpExchange exchange, String jsonLine) throws IOException {
        exchange.getResponseBody().write((jsonLine + "\n").getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    private static String pyEvent(
            String sessionId, String source, int seq, String type, Double videoTimeSec, String dataJson) {
        String timeField = videoTimeSec == null ? "null" : videoTimeSec.toString();
        return "{\"session_id\":\"" + sessionId + "\",\"source\":\"" + source + "\",\"seq\":" + seq
                + ",\"type\":\"" + type + "\",\"video_time_sec\":" + timeField + ",\"data\":" + dataJson + "}";
    }

    @SuppressWarnings("unchecked")
    private static void clearInMemorySessions(WookServiceV2 service) {
        for (String field : List.of("sessions", "latestByOwner", "layoutCache")) {
            Map<?, ?> map = (Map<?, ?>) ReflectionTestUtils.getField(service, field);
            if (map != null) {
                map.clear();
            }
        }
    }

    private void wireRepositoryMocks(ConfigurableApplicationContext ctx) {
        AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
        ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
        SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
        BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
        VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
        ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);
        WookAnalysisResultV2Repository analysisRepo = ctx.getBean(WookAnalysisResultV2Repository.class);
        WookZoneLayoutV2Repository layoutRepo = ctx.getBean(WookZoneLayoutV2Repository.class);

        reset(adminRepo, zoneRepo, seatRepo, branchRepo, vehicleRepo, recordRepo, analysisRepo, layoutRepo);

        when(adminRepo.findById(ADMIN_1A_ID)).thenReturn(Optional.of(admin1A));
        when(adminRepo.findById(ADMIN_1B_ID)).thenReturn(Optional.of(admin1B));
        when(adminRepo.findById(ADMIN_2_ID)).thenReturn(Optional.of(admin2));
        when(branchRepo.findById(BRANCH_1_ID)).thenReturn(Optional.of(branch1));
        when(branchRepo.findById(BRANCH_2_ID)).thenReturn(Optional.of(branch2));
        when(zoneRepo.findById(ZONE_3_ID)).thenReturn(Optional.of(zone3));
        when(zoneRepo.findById(ZONE_4_ID)).thenReturn(Optional.of(zone4));

        when(seatRepo.findAllByZone_ZoneId(anyLong())).thenAnswer(inv -> {
            Long zId = inv.getArgument(0);
            return seatStore.values().stream()
                    .filter(s -> s.getZone().getZoneId().equals(zId))
                    .toList();
        });
        when(seatRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.saveAndFlush(any(SeatEntity.class))).thenAnswer(inv -> {
            SeatEntity s = inv.getArgument(0);
            seatStore.put(s.getSeatId(), s);
            return s;
        });

        when(vehicleRepo.findByPlateIgnoreSpace(anyString())).thenAnswer(inv -> {
            String plate = inv.getArgument(0);
            return vehicleStore.values().stream()
                    .filter(v -> v.getPlateNumber().replace(" ", "").equals(plate))
                    .findFirst();
        });
        when(vehicleRepo.findByPlateIgnoreSpaceForUpdate(anyString())).thenAnswer(inv -> {
            String plate = inv.getArgument(0);
            return vehicleStore.values().stream()
                    .filter(v -> v.getPlateNumber().replace(" ", "").equals(plate))
                    .findFirst();
        });
        when(vehicleRepo.saveAndFlush(any(VehicleEntity.class))).thenAnswer(inv -> {
            VehicleEntity v = inv.getArgument(0);
            if (v.getVehicleId() == null) {
                ReflectionTestUtils.setField(v, "vehicleId", vehicleSeq.incrementAndGet());
            }
            vehicleStore.put(v.getVehicleId(), v);
            return v;
        });

        when(recordRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(recordStore.get(inv.getArgument(0))));
        when(recordRepo.findAllById(any())).thenAnswer(inv -> {
            Iterable<Long> ids = inv.getArgument(0);
            List<ParkingRecordEntity> found = new ArrayList<>();
            for (Long id : ids) {
                ParkingRecordEntity r = recordStore.get(id);
                if (r != null) {
                    found.add(r);
                }
            }
            return found;
        });
        when(recordRepo.findOpenRecords(anyLong(), anyLong())).thenAnswer(inv -> {
            Long bId = inv.getArgument(0);
            Long vId = inv.getArgument(1);
            return recordStore.values().stream()
                    .filter(r -> r.getBranch().getBranchId().equals(bId)
                            && r.getVehicle().getVehicleId().equals(vId)
                            && r.getExitTime() == null)
                    .toList();
        });
        when(recordRepo.findOpenRecordsBySeat(anyLong())).thenAnswer(inv -> {
            Long sId = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getSeat() != null
                            && r.getSeat().getSeatId().equals(sId)
                            && r.getExitTime() == null)
                    .toList();
        });
        when(recordRepo.saveAndFlush(any(ParkingRecordEntity.class))).thenAnswer(inv -> {
            ParkingRecordEntity r = inv.getArgument(0);
            if (r.getRecordId() == null) {
                ReflectionTestUtils.setField(r, "recordId", recordSeq.incrementAndGet());
            }
            recordStore.put(r.getRecordId(), r);
            return r;
        });

        when(analysisRepo.findBySessionIdAndAnalysisVehicleId(anyString(), anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            String vid = inv.getArgument(1);
            return analysisStore.values().stream()
                    .filter(a -> sid.equals(a.getSessionId()) && vid.equals(a.getAnalysisVehicleId()))
                    .findFirst();
        });
        when(analysisRepo.findAllBySessionIdOrderByEntryOrderAscAnalysisRecordIdAsc(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            return analysisStore.values().stream()
                    .filter(a -> sid.equals(a.getSessionId()))
                    .sorted((a, b) -> Integer.compare(a.getEntryOrder(), b.getEntryOrder()))
                    .toList();
        });
        when(analysisRepo.saveAndFlush(any(WookAnalysisResultV2Entity.class))).thenAnswer(inv -> {
            WookAnalysisResultV2Entity a = inv.getArgument(0);
            if (a.getAnalysisRecordId() == null) {
                ReflectionTestUtils.setField(a, "analysisRecordId", analysisSeq.incrementAndGet());
            }
            if (a.getCreatedAt() == null) {
                a.setCreatedAt(LocalDateTime.now());
            }
            analysisStore.put(a.getAnalysisRecordId(), a);
            return a;
        });

        when(layoutRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(layoutStore.get(inv.getArgument(0))));
        when(layoutRepo.saveAndFlush(any(WookZoneLayoutV2Entity.class))).thenAnswer(inv -> {
            WookZoneLayoutV2Entity l = inv.getArgument(0);
            layoutStore.put(l.getZoneId(), l);
            return l;
        });
    }

    private record CapturedPythonRequest(String method, String path, String contentType, String body) {
    }

    static class ControllableTxManager extends AbstractPlatformTransactionManager {
        private final AtomicBoolean failCommits = new AtomicBoolean(false);
        private final AtomicInteger commitCount = new AtomicInteger(0);

        void reset() {
            failCommits.set(false);
            commitCount.set(0);
        }

        void failAllCommits() {
            failCommits.set(true);
        }

        @Override
        protected Object doGetTransaction() throws TransactionException {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
            if (!status.isReadOnly() && failCommits.get()) {
                throw new TransactionSystemException("Simulated commit failure");
            }
            commitCount.incrementAndGet();
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
        }
    }

    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import({
            WookControllerV2.class,
            WookServiceV2.class,
            WookPersistenceV2Service.class,
            SeatController.class,
            SeatService.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class V2TestApplication {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new ControllableTxManager();
        }

        @Bean
        EntityManager entityManager() {
            return mock(EntityManager.class);
        }

        @Bean
        FloorRepository floorRepository() {
            return mock(FloorRepository.class);
        }

        @Bean
        AdminRepository adminRepository() {
            return mock(AdminRepository.class);
        }

        @Bean
        ZoneRepository zoneRepository() {
            return mock(ZoneRepository.class);
        }

        @Bean
        SeatRepository seatRepository() {
            return mock(SeatRepository.class);
        }

        @Bean
        BranchRepository branchRepository() {
            return mock(BranchRepository.class);
        }

        @Bean
        VehicleRepository vehicleRepository() {
            return mock(VehicleRepository.class);
        }

        @Bean
        ParkingRecordRepository parkingRecordRepository() {
            return mock(ParkingRecordRepository.class);
        }

        @Bean
        WookAnalysisResultV2Repository wookAnalysisResultV2Repository() {
            return mock(WookAnalysisResultV2Repository.class);
        }

        @Bean
        WookZoneLayoutV2Repository wookZoneLayoutV2Repository() {
            return mock(WookZoneLayoutV2Repository.class);
        }
    }
}
