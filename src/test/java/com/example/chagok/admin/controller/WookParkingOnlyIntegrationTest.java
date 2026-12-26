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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

import com.example.chagok.ChagokApplication;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookParkingOnlyPersistenceService;
import com.example.chagok.admin.service.WookParkingOnlyService;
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
class WookParkingOnlyIntegrationTest {

    private static final String BASE = "/api/admin/wook-parking-only";
    private static final String BOUNDARY = "wook-parking-only-test-boundary";
    private static final long ADMIN_1_ID = 10L;
    private static final long ADMIN_2_ID = 20L;
    private static final long DELETED_ADMIN_ID = 999L;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final Queue<CapturedPythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<String> currentRequestBody = new ThreadLocal<>();

    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private ConfigurableApplicationContext app;
    private String origin;
    private String admin1Token;
    private String admin2Token;
    private String deletedAdminToken;
    private String memberToken;

    private BranchEntity branch1;
    private BranchEntity branch2;
    private BranchEntity branch3;
    private FloorEntity floor10;
    private FloorEntity floor20;
    private FloorEntity floor30;
    private ZoneEntity zone100;
    private ZoneEntity zone200;
    private ZoneEntity zone300;
    private SeatEntity seat101;
    private SeatEntity seat102;
    private SeatEntity seat103OccupiedFlag;
    private SeatEntity seat104OpenRecordOnly;
    private SeatEntity seat105Inactive;
    private SeatEntity seat201;
    private SeatEntity seat301;
    private AdminEntity admin1;
    private AdminEntity admin2;

    private final Map<Long, BranchEntity> branchStore = new ConcurrentHashMap<>();
    private final Map<Long, FloorEntity> floorStore = new ConcurrentHashMap<>();
    private final Map<Long, ZoneEntity> zoneStore = new ConcurrentHashMap<>();
    private final Map<Long, SeatEntity> seatStore = new ConcurrentHashMap<>();
    private final Map<Long, VehicleEntity> vehicleStore = new ConcurrentHashMap<>();
    private final Map<Long, ParkingRecordEntity> recordStore = new ConcurrentHashMap<>();
    private final Map<Long, WookZoneLayoutV2Entity> layoutStore = new ConcurrentHashMap<>();
    private final AtomicLong vehicleSeq = new AtomicLong(100);
    private final AtomicLong recordSeq = new AtomicLong(1000);
    private final AtomicBoolean failRecordSave = new AtomicBoolean(false);

    private RollbackableTxManager txManager;

    @BeforeAll
    void startEnvironment() throws IOException {
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/admin/wook-parking-only/", exchange -> {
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

        app = new SpringApplicationBuilder(ParkingOnlyTestApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "--app.wook-parking-only.read-timeout=PT5S",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--jwt.expiration-ms=300000");
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");

        JwtProvider jwt = app.getBean(JwtProvider.class);
        admin1Token = jwt.createToken(ADMIN_1_ID, LoginUser.ROLE_ADMIN);
        admin2Token = jwt.createToken(ADMIN_2_ID, LoginUser.ROLE_ADMIN);
        deletedAdminToken = jwt.createToken(DELETED_ADMIN_ID, LoginUser.ROLE_ADMIN);
        memberToken = jwt.createToken(99L, LoginUser.ROLE_MEMBER);
        txManager = app.getBean(RollbackableTxManager.class);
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
        branchStore.clear();
        floorStore.clear();
        zoneStore.clear();
        seatStore.clear();
        vehicleStore.clear();
        recordStore.clear();
        layoutStore.clear();
        vehicleSeq.set(100);
        recordSeq.set(1000);
        failRecordSave.set(false);

        @SuppressWarnings("unchecked")
        var sessions = (Map<String, ?>) ReflectionTestUtils.getField(
                app.getBean(WookParkingOnlyService.class), "sessions");
        if (sessions != null) {
            sessions.clear();
        }
        @SuppressWarnings("unchecked")
        var latestByOwner = (Map<?, ?>) ReflectionTestUtils.getField(
                app.getBean(WookParkingOnlyService.class), "latestByOwner");
        if (latestByOwner != null) {
            latestByOwner.clear();
        }

        branch1 = BranchEntity.builder().branchId(1L).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        branch2 = BranchEntity.builder().branchId(2L).branchCode("PG002").name("판교점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        branch3 = BranchEntity.builder().branchId(3L).branchCode("BS003").name("부산점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(20, 0)).status(BranchStatus.PAUSED).build();
        branchStore.put(1L, branch1);
        branchStore.put(2L, branch2);
        branchStore.put(3L, branch3);

        floor10 = FloorEntity.builder().floorId(10L).branch(branch1).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        floor20 = FloorEntity.builder().floorId(20L).branch(branch2).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        floor30 = FloorEntity.builder().floorId(30L).branch(branch3).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        floorStore.put(10L, floor10);
        floorStore.put(20L, floor20);
        floorStore.put(30L, floor30);

        zone100 = new ZoneEntity(floor10, "A", "강남 A구역");
        ReflectionTestUtils.setField(zone100, "zoneId", 100L);
        zone200 = new ZoneEntity(floor20, "A", "판교 A구역");
        ReflectionTestUtils.setField(zone200, "zoneId", 200L);
        zone300 = new ZoneEntity(floor30, "A", "부산 A구역");
        ReflectionTestUtils.setField(zone300, "zoneId", 300L);
        zoneStore.put(100L, zone100);
        zoneStore.put(200L, zone200);
        zoneStore.put(300L, zone300);

        seat101 = seat(101L, zone100, "A-01", OccupancyStatus.EMPTY, true);
        seat102 = seat(102L, zone100, "A-02", OccupancyStatus.EMPTY, true);
        seat103OccupiedFlag = seat(103L, zone100, "A-03", OccupancyStatus.OCCUPIED, true);
        seat104OpenRecordOnly = seat(104L, zone100, "A-04", OccupancyStatus.EMPTY, true);
        seat105Inactive = seat(105L, zone100, "A-05", OccupancyStatus.EMPTY, false);
        seat201 = seat(201L, zone200, "A-01", OccupancyStatus.EMPTY, true);
        seat301 = seat(301L, zone300, "A-01", OccupancyStatus.EMPTY, true);

        for (SeatEntity s : List.of(
                seat101, seat102, seat103OccupiedFlag, seat104OpenRecordOnly, seat105Inactive, seat201, seat301)) {
            seatStore.put(s.getSeatId(), s);
        }

        // Open parking record linked to seat104 (even though seat104 occupancyStatus is EMPTY)
        VehicleEntity parkedElsewhere = new VehicleEntity("77하7777", "중", VehicleType.NORMAL);
        ReflectionTestUtils.setField(parkedElsewhere, "vehicleId", 50L);
        ReflectionTestUtils.setField(parkedElsewhere, "seat", seat104OpenRecordOnly);
        vehicleStore.put(50L, parkedElsewhere);
        recordStore.put(500L, ParkingRecordEntity.builder()
                .recordId(500L)
                .branch(branch1)
                .seat(seat104OpenRecordOnly)
                .vehicle(parkedElsewhere)
                .entryTime(LocalDateTime.of(2026, 12, 24, 9, 0))
                .exitTime(null)
                .status(RecordStatus.PARKED)
                .build());

        admin1 = AdminEntity.builder().adminId(ADMIN_1_ID).branch(branch1).name("강남관리자").loginId("admin1").password("x").build();
        admin2 = AdminEntity.builder().adminId(ADMIN_2_ID).branch(branch2).name("판교관리자").loginId("admin2").password("x").build();

        txManager.reset();
        wireRepositoryMocks();
        pythonHandler = exchange -> exchange.sendResponseHeaders(500, -1);
    }

    @Test
    void enforcesAdminAuthAllowsBranches123ValidatesHierarchyAndComputesRealOccupiedSeats() throws Exception {
        // 1) Auth checks
        assertThat(get(BASE + "/floors?branchId=1", null).statusCode()).isEqualTo(401);
        assertThat(get(BASE + "/floors?branchId=1", memberToken).statusCode()).isEqualTo(403);
        assertThat(get(BASE + "/floors?branchId=1", deletedAdminToken).statusCode()).isEqualTo(401);

        // 2) Admin assigned to branch 1 can query branches 1, 2, AND 3 (even PAUSED branch 3!)
        for (long branchId : List.of(1L, 2L, 3L)) {
            var floorRes = get(BASE + "/floors?branchId=" + branchId, admin1Token);
            assertThat(floorRes.statusCode()).isEqualTo(200);
            JsonNode floors = jsonMapper.readTree(floorRes.body());
            assertThat(floors).hasSize(1);
            assertThat(floors.get(0).path("branchId").asLong()).isEqualTo(branchId);
        }

        // 3) Invalid branchId & mismatched hierarchy -> 400 with {code, message}
        var badBranch = get(BASE + "/floors?branchId=4", admin1Token);
        assertThat(badBranch.statusCode()).isEqualTo(400);
        assertThat(jsonMapper.readTree(badBranch.body()).path("code").asString()).isEqualTo("INVALID_BRANCH");

        var wrongFloor = get(BASE + "/zones?branchId=1&floorId=20", admin1Token);
        assertThat(wrongFloor.statusCode()).isEqualTo(400);
        assertThat(jsonMapper.readTree(wrongFloor.body()).path("code").asString()).isEqualTo("INVALID_FLOOR");

        var wrongZone = get(BASE + "/seats?branchId=1&floorId=10&zoneId=200", admin1Token);
        assertThat(wrongZone.statusCode()).isEqualTo(400);
        assertThat(jsonMapper.readTree(wrongZone.body()).path("code").asString()).isEqualTo("INVALID_ZONE");

        // 4) GET /seats returns real SeatDto list + deduplicated occupiedSeatIds + occupiedRecords with real plateNumber
        // Add a second open record on seat103OccupiedFlag to verify deduplication,
        // and add a vehicle with stale seat_id=101 (no open record) to verify stale seat_id is NOT returned as occupied!
        VehicleEntity staleSeatedVehicle = new VehicleEntity("11가1111", "소", VehicleType.NORMAL);
        ReflectionTestUtils.setField(staleSeatedVehicle, "vehicleId", 51L);
        ReflectionTestUtils.setField(staleSeatedVehicle, "seat", seat101);
        vehicleStore.put(51L, staleSeatedVehicle);

        recordStore.put(501L, ParkingRecordEntity.builder()
                .recordId(501L)
                .branch(branch1)
                .seat(seat103OccupiedFlag)
                .vehicle(vehicleStore.get(50L))
                .entryTime(LocalDateTime.of(2026, 12, 24, 9, 5))
                .exitTime(null)
                .status(RecordStatus.PARKED)
                .build());

        var seatsRes = get(BASE + "/seats?branchId=1&floorId=10&zoneId=100", admin1Token);
        assertThat(seatsRes.statusCode()).isEqualTo(200);
        JsonNode body = jsonMapper.readTree(seatsRes.body());
        assertThat(body.path("seats")).hasSize(5);
        List<Long> occupiedIds = new ArrayList<>();
        body.path("occupiedSeatIds").forEach(n -> occupiedIds.add(n.asLong()));
        assertThat(occupiedIds).containsExactlyInAnyOrder(103L, 104L);

        JsonNode occupiedRecords = body.path("occupiedRecords");
        assertThat(occupiedRecords).hasSize(2);
        assertThat(occupiedRecords).allSatisfy(rec -> {
            assertThat(rec.path("plateNumber").asString()).isEqualTo("77하7777");
            assertThat(rec.path("vehicleId").asLong()).isEqualTo(50L);
            assertThat(rec.path("seatId").asLong()).isIn(103L, 104L);
            assertThat(rec.path("exitTime").isNull()).isTrue();
        });
    }

    @Test
    void streamsNdjsonResolvesResultsProperlyEnforcesOwnershipAndHandlesUnexpectedEof() throws Exception {
        var startedObserved = new CountDownLatch(1);
        var finishAnalysis = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String reqBody = pythonRequests.peek().body();
            String sessionId = extractFormField(reqBody, "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sessionId
                    + "\",\"type\":\"started\",\"data\":{\"stage\":\"ANALYZING\",\"message\":\"주차 분석 시작\"}}");
            writeLine(exchange, "{\"session_id\":\"" + sessionId
                    + "\",\"type\":\"progress\",\"data\":{\"stage\":\"ANALYZING\",\"message\":\"프레임 분석 중\",\"progress\":45}}");
            startedObserved.countDown();
            awaitLatch(finishAnalysis);
            writeLine(exchange, "{\"session_id\":\"" + sessionId
                    + "\",\"type\":\"completed\",\"data\":{\"results\":["
                    + "{\"analysis_vehicle_id\":\"v-1\",\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"]},"
                    + "{\"analysis_vehicle_id\":\"v-2\",\"parking_status\":\"PARKED\",\"seat_ids\":[],\"seat_nos\":[\"A-02\"]},"
                    + "{\"analysis_vehicle_id\":\"v-3\",\"parking_status\":\"PARKED\",\"seat_ids\":[103],\"seat_nos\":[\"A-03\"]},"
                    + "{\"analysis_vehicle_id\":\"v-4\",\"parking_status\":\"PARKED\",\"seat_ids\":[101,102],\"seat_nos\":[\"A-01\",\"A-02\"]},"
                    + "{\"analysis_vehicle_id\":\"v-5\",\"parking_status\":\"PARKED\",\"seat_ids\":[201],\"seat_nos\":[\"A-01\"]},"
                    + "{\"analysis_vehicle_id\":\"v-6\",\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-02\"]},"
                    + "{\"analysis_vehicle_id\":\"v-7\",\"parking_status\":\"WRONG_PARKING\",\"seat_ids\":[102],\"seat_nos\":[\"A-02\"]}"
                    + "]}}");
        };

        var createRes = postSession(1L, 10L, 100L, "geometry", admin1Token);
        assertThat(createRes.statusCode()).isEqualTo(202);
        JsonNode accepted = jsonMapper.readTree(createRes.body());
        String sessionId = accepted.path("sessionId").asString();
        assertThat(accepted.path("status").asString()).isEqualTo("RUNNING");

        // Verify Python request contract
        assertThat(startedObserved.await(5, SECONDS)).isTrue();
        CapturedPythonRequest pyReq = pythonRequests.peek();
        assertThat(pyReq).isNotNull();
        assertThat(pyReq.path()).isEqualTo("/admin/wook-parking-only/analyze");
        assertThat(extractFormField(pyReq.body(), "parking_engine")).isEqualTo("geometry");
        JsonNode contextJson = jsonMapper.readTree(extractFormField(pyReq.body(), "context"));
        assertThat(contextJson.path("zone_id").asLong()).isEqualTo(100L);
        assertThat(contextJson.path("seats")).hasSize(5);
        assertThat(contextJson.path("seats").get(0).path("canonical_no").asString()).isEqualTo("01");

        // While RUNNING: results MUST be empty, stage/progress/message updated
        JsonNode running = waitUntil(sessionId, admin1Token, s -> s.path("progress").asInt(-1) == 45);
        assertThat(running.path("status").asString()).isEqualTo("RUNNING");
        assertThat(running.path("stage").asString()).isEqualTo("ANALYZING");
        assertThat(running.path("results")).isEmpty();

        // Other admin cannot access session -> 403; unknown session -> 404
        assertThat(get(BASE + "/sessions/" + sessionId, admin2Token).statusCode()).isEqualTo(403);
        assertThat(get(BASE + "/sessions/no-such-session", admin1Token).statusCode()).isEqualTo(404);

        // Complete stream and verify all 7 result resolution cases
        finishAnalysis.countDown();
        JsonNode done = waitUntil(sessionId, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));
        assertThat(done.path("stage").asString()).isEqualTo("COMPLETED");
        assertThat(done.path("error").isNull()).isTrue();
        assertThat(done.path("results")).hasSize(7);

        Map<String, JsonNode> byId = new HashMap<>();
        done.path("results").forEach(r -> byId.put(r.path("analysisVehicleId").asString(), r));

        // v-1: valid single PARKED -> savable
        assertThat(byId.get("v-1").path("seatId").asLong()).isEqualTo(101L);
        assertThat(byId.get("v-1").path("saveBlocked").asBoolean()).isFalse();
        // v-2: seat_ids omitted, seat_nos only -> uniquely matched to seat 102!
        assertThat(byId.get("v-2").path("seatId").asLong()).isEqualTo(102L);
        assertThat(byId.get("v-2").path("seatNo").asString()).isEqualTo("A-02");
        assertThat(byId.get("v-2").path("saveBlocked").asBoolean()).isFalse();
        // v-3: already occupied seat -> returned with saveBlocked=true
        assertThat(byId.get("v-3").path("seatId").asLong()).isEqualTo(103L);
        assertThat(byId.get("v-3").path("saveBlocked").asBoolean()).isTrue();
        // v-4: multi-seat -> blocked, seatId=null
        assertThat(byId.get("v-4").path("seatId").isNull()).isTrue();
        assertThat(byId.get("v-4").path("saveBlocked").asBoolean()).isTrue();
        // v-5: out-of-zone seat_id (201) -> NOT auto-corrected via seat_nos!
        assertThat(byId.get("v-5").path("seatId").isNull()).isTrue();
        assertThat(byId.get("v-5").path("saveBlocked").asBoolean()).isTrue();
        // v-6: seat_id (101) & seat_no ("A-02") mismatch -> NOT auto-corrected!
        assertThat(byId.get("v-6").path("seatId").isNull()).isTrue();
        assertThat(byId.get("v-6").path("saveBlocked").asBoolean()).isTrue();
        // v-7: non-PARKED (WRONG_PARKING) -> preserves original status & saveBlocked=true
        assertThat(byId.get("v-7").path("parkingStatus").asString()).isEqualTo("WRONG_PARKING");
        assertThat(byId.get("v-7").path("saveBlocked").asBoolean()).isTrue();

        // Analysis alone MUST NOT modify DB state!
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(seat102.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(recordStore).hasSize(1);

        // Stream EOF without completed -> FAILED (UNEXPECTED_EOF)
        pythonRequests.clear();
        pythonHandler = exchange -> {
            String sid = extractFormField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"type\":\"started\",\"data\":{\"stage\":\"ANALYZING\",\"message\":\"시작\"}}");
        };
        String eofSessionId = jsonMapper.readTree(postSession(1L, 10L, 100L, "slot", admin1Token).body())
                .path("sessionId").asString();
        JsonNode failed = waitUntil(eofSessionId, admin1Token, s -> "FAILED".equals(s.path("status").asString()));
        assertThat(failed.path("stage").asString()).isEqualTo("FAILED");
        assertThat(failed.path("results")).isEmpty();
        assertThat(failed.path("error").path("code").asString()).isEqualTo("UNEXPECTED_EOF");
    }

    @Test
    void savesNewAndExistingVehiclesUpdatesVehicleSeatIdBlocksOccupiedAndCrossBranchOpenAndPreventsDuplicates()
            throws Exception {
        // Seed existing vehicle with stale seat_id (201) and an EXITED record (no open record -> save ALLOWED!)
        VehicleEntity existingFreeVehicle = new VehicleEntity("34나 5678", "소", VehicleType.NORMAL);
        ReflectionTestUtils.setField(existingFreeVehicle, "vehicleId", 60L);
        ReflectionTestUtils.setField(existingFreeVehicle, "seat", seat201);
        vehicleStore.put(60L, existingFreeVehicle);
        recordStore.put(600L, ParkingRecordEntity.builder()
                .recordId(600L).branch(branch2).seat(seat201).vehicle(existingFreeVehicle)
                .entryTime(LocalDateTime.of(2026, 12, 23, 10, 0))
                .exitTime(LocalDateTime.of(2026, 12, 23, 12, 0))
                .status(RecordStatus.EXITED).build());

        // Seed existing vehicle currently parked (exitTime=null) in BRANCH 2 -> MUST block save in BRANCH 1!
        VehicleEntity parkedInBranch2 = new VehicleEntity("56다7890", "중", VehicleType.EV);
        ReflectionTestUtils.setField(parkedInBranch2, "vehicleId", 70L);
        ReflectionTestUtils.setField(parkedInBranch2, "seat", seat201);
        vehicleStore.put(70L, parkedInBranch2);
        recordStore.put(700L, ParkingRecordEntity.builder()
                .recordId(700L).branch(branch2).seat(seat201).vehicle(parkedInBranch2)
                .entryTime(LocalDateTime.of(2026, 12, 24, 11, 0))
                .exitTime(null)
                .status(RecordStatus.PARKED).build());

        pythonHandler = exchange -> {
            String sid = extractFormField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"type\":\"completed\",\"data\":{\"results\":["
                    + "{\"analysis_vehicle_id\":\"v-new\",\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"]},"
                    + "{\"analysis_vehicle_id\":\"v-existing\",\"parking_status\":\"PARKED\",\"seat_ids\":[102],\"seat_nos\":[\"A-02\"]},"
                    + "{\"analysis_vehicle_id\":\"v-occupied\",\"parking_status\":\"PARKED\",\"seat_ids\":[104],\"seat_nos\":[\"A-04\"]}"
                    + "]}}");
        };

        String sessionId = jsonMapper.readTree(postSession(1L, 10L, 100L, "geometry", admin1Token).body())
                .path("sessionId").asString();
        waitUntil(sessionId, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));

        // 1) Cross-branch open record blocks save with 409 VEHICLE_ALREADY_PARKED (does NOT alter branch 2 record!)
        var crossBranchRes = postSave(sessionId, "v-new",
                "{\"plateNumber\":\"56다 7890\",\"entryTime\":\"2026-12-24T14:30:00\"}", admin1Token);
        assertThat(crossBranchRes.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(crossBranchRes.body()).path("code").asString())
                .isEqualTo("VEHICLE_ALREADY_PARKED");
        assertThat(recordStore.get(700L).getExitTime()).isNull();
        assertThat(recordStore.get(700L).getBranch().getBranchId()).isEqualTo(2L);

        // 2) Missing entryTime -> 400 (never auto-fills current time)
        var missingTimeRes = postSave(sessionId, "v-new", "{\"plateNumber\":\"12가3456\"}", admin1Token);
        assertThat(missingTimeRes.statusCode()).isEqualTo(400);
        assertThat(jsonMapper.readTree(missingTimeRes.body()).path("code").asString())
                .isEqualTo("INVALID_ENTRY_TIME");

        // 3) Retry SAME row with a brand-new plate (+ untrusted branchId/seatId/status/exitTime ignored!)
        var newSaveRes = postSave(sessionId, "v-new", """
                {
                  "plateNumber": " 12가 3456 ",
                  "entryTime": "2026-12-24T14:30:00",
                  "branchId": 3,
                  "seatId": 301,
                  "vehicleId": 9999,
                  "status": "EXITED",
                  "exitTime": "2026-12-24T16:00:00"
                }
                """, admin1Token);
        assertThat(newSaveRes.statusCode()).isEqualTo(200);
        JsonNode savedNew = jsonMapper.readTree(newSaveRes.body());
        long newRecordId = savedNew.path("recordId").asLong();
        long newVehicleId = savedNew.path("vehicleId").asLong();
        assertThat(savedNew.path("branchId").asLong()).isEqualTo(1L);
        assertThat(savedNew.path("seatId").asLong()).isEqualTo(101L);
        assertThat(savedNew.path("plateNumber").asString()).isEqualTo("12가3456");
        assertThat(savedNew.path("entryTime").asString()).isEqualTo("2026-12-24T14:30:00");
        assertThat(savedNew.path("exitTime").isNull()).isTrue();
        assertThat(savedNew.path("status").asString()).isEqualTo("PARKED");

        VehicleEntity createdVehicle = vehicleStore.get(newVehicleId);
        assertThat(createdVehicle.getVehicleSize()).isNull();
        assertThat(createdVehicle.getVehicleType()).isEqualTo(VehicleType.NORMAL);
        assertThat(createdVehicle.getSeat().getSeatId()).isEqualTo(101L);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);

        // 4) Duplicate save on same row -> returns existing ParkingRecordDto, NO extra record created!
        int recordCountAfterFirst = recordStore.size();
        var dupRes = postSave(sessionId, "v-new",
                "{\"plateNumber\":\"12가3456\",\"entryTime\":\"2026-12-24T14:30:00\"}", admin1Token);
        assertThat(dupRes.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(dupRes.body()).path("recordId").asLong()).isEqualTo(newRecordId);
        assertThat(recordStore).hasSize(recordCountAfterFirst);

        // 5) Existing vehicle with stale seat_id (201) and NO open record -> reuses vehicleId=60 & updates seat_id=102!
        var existingSaveRes = postSave(sessionId, "v-existing",
                "{\"plateNumber\":\"34나5678\",\"entryTime\":\"2026-12-24T14:35:00\"}", admin1Token);
        assertThat(existingSaveRes.statusCode()).isEqualTo(200);
        JsonNode savedExisting = jsonMapper.readTree(existingSaveRes.body());
        assertThat(savedExisting.path("vehicleId").asLong()).isEqualTo(60L);
        assertThat(savedExisting.path("seatId").asLong()).isEqualTo(102L);
        assertThat(existingFreeVehicle.getSeat().getSeatId()).isEqualTo(102L);
        assertThat(seat102.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);

        // 6) Occupied seat (seat104 has open record) -> 409 SEAT_OCCUPIED
        var occupiedRes = postSave(sessionId, "v-occupied",
                "{\"plateNumber\":\"99하9999\",\"entryTime\":\"2026-12-24T14:40:00\"}", admin1Token);
        assertThat(occupiedRes.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(occupiedRes.body()).path("code").asString()).isEqualTo("SEAT_OCCUPIED");

        // 7) Session status reflects saved records
        JsonNode statusAfterSave = jsonMapper.readTree(get(BASE + "/sessions/" + sessionId, admin1Token).body());
        assertThat(statusAfterSave.path("results").get(0).path("record").path("recordId").asLong())
                .isEqualTo(newRecordId);
    }

    @Test
    void rollsBackNewVehicleAndSeatIdUpdateCompletelyOnFailureAndLeavesSessionUnsaved() throws Exception {
        pythonHandler = exchange -> {
            String sid = extractFormField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"type\":\"completed\",\"data\":{\"results\":["
                    + "{\"analysis_vehicle_id\":\"v-rb\",\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"]}"
                    + "]}}");
        };

        String sessionId = jsonMapper.readTree(postSession(1L, 10L, 100L, "geometry", admin1Token).body())
                .path("sessionId").asString();
        waitUntil(sessionId, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));

        int initialVehicles = vehicleStore.size();
        int initialRecords = recordStore.size();

        // Force failure right when ParkingRecordEntity is saved (AFTER new VehicleEntity creation AND vehicle.seat_id update!)
        failRecordSave.set(true);
        var failedRes = postSave(sessionId, "v-rb",
                "{\"plateNumber\":\"88마8888\",\"entryTime\":\"2026-12-24T15:00:00\"}", admin1Token);
        assertThat(failedRes.statusCode()).isGreaterThanOrEqualTo(500);

        // Entire transaction rolled back: no new vehicle, seat101 still EMPTY, no new record, session row record still null!
        assertThat(vehicleStore).hasSize(initialVehicles);
        assertThat(recordStore).hasSize(initialRecords);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);

        JsonNode afterRollback = jsonMapper.readTree(get(BASE + "/sessions/" + sessionId, admin1Token).body());
        assertThat(afterRollback.path("results").get(0).path("record").isNull()).isTrue();

        // Recover -> retry succeeds cleanly
        failRecordSave.set(false);
        var retryRes = postSave(sessionId, "v-rb",
                "{\"plateNumber\":\"88마8888\",\"entryTime\":\"2026-12-24T15:00:00\"}", admin1Token);
        assertThat(retryRes.statusCode()).isEqualTo(200);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
    }

    @Test
    void completesInBackgroundWithoutPollingRestoresLatestSessionWithLogsDeduplicatesAndEnforcesOwnership()
            throws Exception {
        // Before any session exists -> 204; auth & invalid branch checks enforced
        assertThat(get(BASE + "/sessions/latest?branchId=1", null).statusCode()).isEqualTo(401);
        assertThat(get(BASE + "/sessions/latest?branchId=1", memberToken).statusCode()).isEqualTo(403);
        assertThat(get(BASE + "/sessions/latest?branchId=1", deletedAdminToken).statusCode()).isEqualTo(401);
        assertThat(get(BASE + "/sessions/latest?branchId=4", admin1Token).statusCode()).isEqualTo(400);
        assertThat(get(BASE + "/sessions/latest?branchId=1", admin1Token).statusCode()).isEqualTo(204);

        var pythonFinished = new CountDownLatch(1);
        pythonHandler = exchange -> {
            String sid = extractFormField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"seq\":1,\"type\":\"started\",\"video_time_sec\":0.0,\"data\":{\"stage\":\"ANALYZING\",\"message\":\"분석 시작\"}}");
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"seq\":2,\"type\":\"progress\",\"video_time_sec\":1.5,\"data\":{\"stage\":\"ANALYZING\",\"message\":\"차량 추적 중\",\"progress\":50}}");
            // Duplicate seq=2 must NOT create duplicate analysisLogs!
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"seq\":2,\"type\":\"progress\",\"video_time_sec\":1.5,\"data\":{\"stage\":\"ANALYZING\",\"message\":\"차량 추적 중\",\"progress\":50}}");
            writeLine(exchange, "{\"session_id\":\"" + sid
                    + "\",\"seq\":3,\"type\":\"completed\",\"video_time_sec\":4.2,\"data\":{\"message\":\"분석 완료\",\"results\":["
                    + "{\"analysis_vehicle_id\":\"v-bg\",\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"],\"video_time_sec\":3.8}"
                    + "]}}");
            pythonFinished.countDown();
        };

        // Start session and DO NOT poll at all until Python finishes
        var acceptedRes = postSession(1L, 10L, 100L, "slot", "2.4", admin1Token);
        assertThat(acceptedRes.statusCode()).isEqualTo(202);
        JsonNode accepted = jsonMapper.readTree(acceptedRes.body());
        String sessionId = accepted.path("sessionId").asString();
        assertThat(accepted.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.4);

        assertThat(pythonFinished.await(5, SECONDS)).isTrue();

        // Wait briefly for server worker thread to process final completed event, without polling during execution
        JsonNode latest = null;
        for (int i = 0; i < 40; i++) {
            var res = get(BASE + "/sessions/latest?branchId=1", admin1Token);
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
        assertThat(latest.path("sessionId").asString()).isEqualTo(sessionId);
        assertThat(latest.path("branchId").asLong()).isEqualTo(1L);
        assertThat(latest.path("floorId").asLong()).isEqualTo(10L);
        assertThat(latest.path("zoneId").asLong()).isEqualTo(100L);
        assertThat(latest.path("parkingEngine").asString()).isEqualTo("slot");
        assertThat(latest.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.4);
        assertThat(latest.path("results")).hasSize(1);
        assertThat(latest.path("results").get(0).path("analysisVehicleId").asString()).isEqualTo("v-bg");
        assertThat(latest.path("results").get(0).path("videoTimeSec").asDouble()).isEqualTo(3.8);
        assertThat(latest.path("results").get(0).path("record").isNull()).isTrue();
        // Logs: accepted + started + single progress(deduped!) + completed = 4
        assertThat(latest.path("analysisLogs")).hasSize(4);

        // GET /sessions/{sessionId} matches latest identically
        JsonNode byId = jsonMapper.readTree(get(BASE + "/sessions/" + sessionId, admin1Token).body());
        assertThat(byId).isEqualTo(latest);

        // Branch & admin ownership: admin2 cannot see admin1's latest (204) or session (403);
        // admin1 on branch 2 has no session (204)
        assertThat(get(BASE + "/sessions/latest?branchId=1", admin2Token).statusCode()).isEqualTo(204);
        assertThat(get(BASE + "/sessions/" + sessionId, admin2Token).statusCode()).isEqualTo(403);
        assertThat(get(BASE + "/sessions/latest?branchId=2", admin1Token).statusCode()).isEqualTo(204);

        // Manual save only: completing and restoring MUST NOT create operational DB records or occupy seat101
        assertThat(recordStore).hasSize(1);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
    }

    @Test
    void validatesVehicleRetentionSecDefaultsBoundaryValuesRejectsInvalidAndIsolatesConcurrentSessions()
            throws Exception {
        // Invalid inputs -> 400 (never silently clamped or coerced to 0)
        for (String bad : List.of("0", "1.19", "3.01", "-1.2", "NaN", "Infinity", "-Infinity", "abc", "1.5d")) {
            var res = postSession(1L, 10L, 100L, "geometry", bad, admin1Token);
            assertThat(res.statusCode()).as("retention=%s", bad).isEqualTo(400);
            assertThat(jsonMapper.readTree(res.body()).path("code").asString())
                    .isEqualTo("INVALID_VEHICLE_RETENTION_SEC");
        }
        assertThat(pythonRequests).isEmpty();

        // Omitted and blank inputs default to 1.2 (never 0!)
        pythonHandler = exchange -> {
            String sid = extractFormField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"type\":\"completed\",\"data\":{\"results\":[]}}");
        };

        var omittedRes = postSession(1L, 10L, 100L, "geometry", null, admin1Token);
        assertThat(omittedRes.statusCode()).isEqualTo(202);
        String omittedSid = jsonMapper.readTree(omittedRes.body()).path("sessionId").asString();
        assertThat(jsonMapper.readTree(omittedRes.body()).path("analysisOptions").path("vehicleRetentionSec").asDouble())
                .isEqualTo(1.2);
        waitUntil(omittedSid, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));
        JsonNode omittedPyOpts = jsonMapper.readTree(extractFormField(pythonRequests.poll().body(), "options"));
        assertThat(omittedPyOpts.path("relink_limit_sec").asDouble()).isEqualTo(1.2);
        assertThat(omittedPyOpts.path("track_buffer_sec").asDouble()).isEqualTo(1.2);
        assertThat(omittedPyOpts.path("stop_confirm_sec").asDouble()).isEqualTo(2.0);
        assertThat(omittedPyOpts.path("parking_confirm_sec").asDouble()).isEqualTo(2.0);
        assertThat(omittedPyOpts.has("plate_frame_step")).isFalse();

        var blankRes = postSession(1L, 10L, 100L, "geometry", "   ", admin1Token);
        assertThat(blankRes.statusCode()).isEqualTo(202);
        String blankSid = jsonMapper.readTree(blankRes.body()).path("sessionId").asString();
        assertThat(jsonMapper.readTree(blankRes.body()).path("analysisOptions").path("vehicleRetentionSec").asDouble())
                .isEqualTo(1.2);
        waitUntil(blankSid, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));
        JsonNode blankPyOpts = jsonMapper.readTree(extractFormField(pythonRequests.poll().body(), "options"));
        assertThat(blankPyOpts.path("relink_limit_sec").asDouble()).isEqualTo(1.2);
        assertThat(blankPyOpts.path("track_buffer_sec").asDouble()).isEqualTo(1.2);

        // Upper boundary 3.0
        var maxRes = postSession(1L, 10L, 100L, "geometry", "3", admin1Token);
        assertThat(maxRes.statusCode()).isEqualTo(202);
        String maxSid = jsonMapper.readTree(maxRes.body()).path("sessionId").asString();
        waitUntil(maxSid, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));
        JsonNode maxPyOpts = jsonMapper.readTree(extractFormField(pythonRequests.poll().body(), "options"));
        assertThat(maxPyOpts.path("relink_limit_sec").asDouble()).isEqualTo(3.0);
        assertThat(maxPyOpts.path("track_buffer_sec").asDouble()).isEqualTo(3.0);

        // Concurrent option isolation: Session A (1.2s) and Session B (2.4s) run simultaneously!
        pythonRequests.clear();
        var bothArrived = new CountDownLatch(2);
        var releaseBoth = new CountDownLatch(1);
        Map<String, JsonNode> optionsBySessionId = new ConcurrentHashMap<>();

        pythonHandler = exchange -> {
            String body = currentRequestBody.get();
            String sid = extractFormField(body, "session_id");
            optionsBySessionId.put(sid, jsonMapper.readTree(extractFormField(body, "options")));
            bothArrived.countDown();
            awaitLatch(releaseBoth);
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"type\":\"completed\",\"data\":{\"results\":[]}}");
        };

        String sidA = jsonMapper.readTree(postSession(1L, 10L, 100L, "geometry", "1.2", admin1Token).body())
                .path("sessionId").asString();
        String sidB = jsonMapper.readTree(postSession(2L, 20L, 200L, "slot", "2.4", admin2Token).body())
                .path("sessionId").asString();
        assertThat(bothArrived.await(5, SECONDS)).isTrue();
        releaseBoth.countDown();

        JsonNode doneA = waitUntil(sidA, admin1Token, s -> "COMPLETED".equals(s.path("status").asString()));
        JsonNode doneB = waitUntil(sidB, admin2Token, s -> "COMPLETED".equals(s.path("status").asString()));

        assertThat(optionsBySessionId.get(sidA).path("relink_limit_sec").asDouble()).isEqualTo(1.2);
        assertThat(optionsBySessionId.get(sidA).path("track_buffer_sec").asDouble()).isEqualTo(1.2);
        assertThat(optionsBySessionId.get(sidB).path("relink_limit_sec").asDouble()).isEqualTo(2.4);
        assertThat(optionsBySessionId.get(sidB).path("track_buffer_sec").asDouble()).isEqualTo(2.4);
        assertThat(doneA.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(1.2);
        assertThat(doneB.path("analysisOptions").path("vehicleRetentionSec").asDouble()).isEqualTo(2.4);
    }

    @Test
    @Timeout(60)
    void mainApplicationRegistersWookParkingOnlyBeansAndJpaRepository() {
        try (var main = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/startup_check",
                "--spring.jpa.hibernate.ddl-auto=none",
                "--spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
                "--spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
                "--spring.sql.init.mode=never",
                "--app.plate-api.base-url=http://127.0.0.1:1",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--jwt.expiration-ms=300000")) {
            assertThat(main.getBean(WookParkingOnlyController.class)).isNotNull();
            assertThat(main.getBean(WookParkingOnlyService.class)).isNotNull();
            assertThat(main.getBean(WookParkingOnlyPersistenceService.class)).isNotNull();
            assertThat(main.getBean(WookParkingOnlyRepository.class)).isNotNull();
        }
    }

    private void wireRepositoryMocks() {
        AdminRepository adminRepo = app.getBean(AdminRepository.class);
        BranchRepository branchRepo = app.getBean(BranchRepository.class);
        FloorRepository floorRepo = app.getBean(FloorRepository.class);
        ZoneRepository zoneRepo = app.getBean(ZoneRepository.class);
        SeatRepository seatRepo = app.getBean(SeatRepository.class);
        VehicleRepository vehicleRepo = app.getBean(VehicleRepository.class);
        ParkingRecordRepository recordRepo = app.getBean(ParkingRecordRepository.class);
        WookZoneLayoutV2Repository layoutRepo = app.getBean(WookZoneLayoutV2Repository.class);
        WookParkingOnlyRepository parkingOnlyRepo = app.getBean(WookParkingOnlyRepository.class);

        reset(adminRepo, branchRepo, floorRepo, zoneRepo, seatRepo, vehicleRepo, recordRepo, layoutRepo, parkingOnlyRepo);

        when(adminRepo.findById(ADMIN_1_ID)).thenReturn(Optional.of(admin1));
        when(adminRepo.findById(ADMIN_2_ID)).thenReturn(Optional.of(admin2));
        when(adminRepo.findById(DELETED_ADMIN_ID)).thenReturn(Optional.empty());

        when(branchRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(branchStore.get(inv.getArgument(0))));
        when(floorRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(floorStore.get(inv.getArgument(0))));
        when(floorRepo.findAllByBranch_BranchIdOrderByFloorOrderAsc(anyLong())).thenAnswer(inv -> {
            long bid = inv.getArgument(0);
            return floorStore.values().stream()
                    .filter(f -> f.getBranch().getBranchId().equals(bid))
                    .toList();
        });
        when(zoneRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(zoneStore.get(inv.getArgument(0))));
        when(zoneRepo.findAllByFloor_FloorId(anyLong())).thenAnswer(inv -> {
            long fid = inv.getArgument(0);
            return zoneStore.values().stream()
                    .filter(z -> z.getFloor().getFloorId().equals(fid))
                    .toList();
        });

        when(seatRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.findAllByZone_ZoneId(anyLong())).thenAnswer(inv -> {
            long zid = inv.getArgument(0);
            return seatStore.values().stream()
                    .filter(s -> s.getZone().getZoneId().equals(zid))
                    .toList();
        });
        when(seatRepo.saveAndFlush(any(SeatEntity.class))).thenAnswer(inv -> {
            SeatEntity s = inv.getArgument(0);
            seatStore.put(s.getSeatId(), s);
            return s;
        });

        when(vehicleRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(vehicleStore.get(inv.getArgument(0))));
        when(vehicleRepo.findByPlateIgnoreSpace(anyString())).thenAnswer(inv -> findVehicleByPlate(inv.getArgument(0)));
        when(vehicleRepo.findByPlateIgnoreSpaceForUpdate(anyString())).thenAnswer(inv -> findVehicleByPlate(inv.getArgument(0)));
        when(vehicleRepo.saveAndFlush(any(VehicleEntity.class))).thenAnswer(inv -> {
            VehicleEntity v = inv.getArgument(0);
            if (v.getVehicleId() == null) {
                long id = vehicleSeq.incrementAndGet();
                ReflectionTestUtils.setField(v, "vehicleId", id);
                txManager.recordUndo(() -> vehicleStore.remove(id));
            }
            vehicleStore.put(v.getVehicleId(), v);
            return v;
        });

        when(recordRepo.saveAndFlush(any(ParkingRecordEntity.class))).thenAnswer(inv -> {
            if (failRecordSave.get()) {
                throw new RuntimeException("Simulated DB write failure during parking_record insert");
            }
            ParkingRecordEntity r = inv.getArgument(0);
            if (r.getRecordId() == null) {
                long id = recordSeq.incrementAndGet();
                ReflectionTestUtils.setField(r, "recordId", id);
                txManager.recordUndo(() -> recordStore.remove(id));
            }
            recordStore.put(r.getRecordId(), r);
            return r;
        });

        when(layoutRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(layoutStore.get(inv.getArgument(0))));

        when(parkingOnlyRepo.findOpenRecordSeatIdsByZoneId(anyLong())).thenAnswer(inv -> {
            long zid = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getExitTime() == null && r.getSeat() != null
                            && r.getSeat().getZone().getZoneId().equals(zid))
                    .map(r -> r.getSeat().getSeatId())
                    .distinct()
                    .toList();
        });
        when(parkingOnlyRepo.findOpenRecordsByZone(anyLong(), anyLong(), anyLong())).thenAnswer(inv -> {
            long bid = inv.getArgument(0);
            long fid = inv.getArgument(1);
            long zid = inv.getArgument(2);
            return recordStore.values().stream()
                    .filter(r -> r.getExitTime() == null
                            && r.getBranch().getBranchId().equals(bid)
                            && r.getSeat() != null
                            && r.getSeat().getZone().getZoneId().equals(zid)
                            && r.getSeat().getZone().getFloor().getFloorId().equals(fid))
                    .toList();
        });
        when(parkingOnlyRepo.existsOpenRecordByVehicleId(anyLong())).thenAnswer(inv -> {
            long vid = inv.getArgument(0);
            return recordStore.values().stream()
                    .anyMatch(r -> r.getExitTime() == null && r.getVehicle().getVehicleId().equals(vid));
        });
        when(parkingOnlyRepo.existsOpenRecordBySeatId(anyLong())).thenAnswer(inv -> {
            long sid = inv.getArgument(0);
            return recordStore.values().stream()
                    .anyMatch(r -> r.getExitTime() == null && r.getSeat() != null && r.getSeat().getSeatId().equals(sid));
        });
        when(parkingOnlyRepo.updateVehicleSeat(anyLong(), any(SeatEntity.class), any(LocalDateTime.class)))
                .thenAnswer(inv -> {
                    Long vid = inv.getArgument(0);
                    SeatEntity newSeat = inv.getArgument(1);
                    VehicleEntity v = vehicleStore.get(vid);
                    if (v == null) {
                        return 0;
                    }
                    SeatEntity prevSeat = v.getSeat();
                    ReflectionTestUtils.setField(v, "seat", newSeat);
                    txManager.recordUndo(() -> ReflectionTestUtils.setField(v, "seat", prevSeat));
                    return 1;
                });
    }

    private Optional<VehicleEntity> findVehicleByPlate(String normalized) {
        return vehicleStore.values().stream()
                .filter(v -> v.getPlateNumber().replace(" ", "").equals(normalized))
                .findFirst();
    }

    private static SeatEntity seat(Long id, ZoneEntity zone, String seatNo, OccupancyStatus status, boolean active) {
        SeatEntity s = new SeatEntity(zone, seatNo, SeatType.NORMAL);
        ReflectionTestUtils.setField(s, "seatId", id);
        s.updateOccupancy(status, null);
        s.changeActive(active);
        return s;
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postSession(
            Long branchId, Long floorId, Long zoneId, String engine, String token) throws Exception {
        return postSession(branchId, floorId, zoneId, engine, null, token);
    }

    private HttpResponse<String> postSession(
            Long branchId,
            Long floorId,
            Long zoneId,
            String engine,
            String vehicleRetentionSec,
            String token) throws Exception {
        StringBuilder sb = new StringBuilder();
        appendField(sb, "branchId", String.valueOf(branchId));
        appendField(sb, "floorId", String.valueOf(floorId));
        appendField(sb, "zoneId", String.valueOf(zoneId));
        appendField(sb, "parkingEngine", engine);
        if (vehicleRetentionSec != null) {
            appendField(sb, "vehicleRetentionSec", vehicleRetentionSec);
        }
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"parkingVideo\"; filename=\"parking.mp4\"\r\n")
                .append("Content-Type: video/mp4\r\n\r\n")
                .append("FAKE_VIDEO_BYTES\r\n")
                .append("--").append(BOUNDARY).append("--\r\n");

        var req = HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofByteArray(sb.toString().getBytes(ISO_8859_1)));
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postSave(
            String sessionId, String analysisVehicleId, String jsonBody, String token) throws Exception {
        var req = HttpRequest.newBuilder(
                        URI.create(origin + BASE + "/sessions/" + sessionId + "/results/" + analysisVehicleId + "/save"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, UTF_8));
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private JsonNode waitUntil(
            String sessionId, String token, java.util.function.Predicate<JsonNode> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            var res = get(BASE + "/sessions/" + sessionId, token);
            assertThat(res.statusCode()).isEqualTo(200);
            last = jsonMapper.readTree(res.body());
            if (condition.test(last)) {
                return last;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Condition not met in time. Last response: " + last);
    }

    private static void appendField(StringBuilder sb, String name, String value) {
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                .append(value).append("\r\n");
    }

    private static void startNdjson(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_NDJSON_VALUE);
        exchange.sendResponseHeaders(200, 0);
    }

    private static void writeLine(HttpExchange exchange, String json) throws IOException {
        exchange.getResponseBody().write((json + "\n").getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(5, SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String extractFormField(String multipartBody, String fieldName) {
        Pattern p = Pattern.compile("name=\"" + Pattern.quote(fieldName) + "\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n(.*?)\\r\\n--", Pattern.DOTALL);
        Matcher m = p.matcher(multipartBody);
        assertThat(m.find()).as("Multipart field %s not found in %s", fieldName, multipartBody).isTrue();
        return m.group(1);
    }

    private record CapturedPythonRequest(String method, String path, String contentType, String body) {
    }

    static class RollbackableTxManager extends AbstractPlatformTransactionManager {
        private final ThreadLocal<List<Runnable>> undos = ThreadLocal.withInitial(ArrayList::new);
        private final AtomicBoolean failCommit = new AtomicBoolean(false);

        void reset() {
            failCommit.set(false);
            undos.get().clear();
        }

        void recordUndo(Runnable undo) {
            undos.get().add(undo);
        }

        @Override
        protected Object doGetTransaction() throws TransactionException {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
            undos.get().clear();
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
            if (failCommit.get()) {
                doRollback(status);
                throw new TransactionSystemException("Simulated commit failure");
            }
            undos.get().clear();
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
            List<Runnable> actions = undos.get();
            for (int i = actions.size() - 1; i >= 0; i--) {
                actions.get(i).run();
            }
            actions.clear();
        }
    }

    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import({
            WookParkingOnlyController.class,
            WookParkingOnlyService.class,
            WookParkingOnlyPersistenceService.class,
            AccessChecker.class,
            GlobalExceptionHandler.class,
            SecurityConfig.class,
            JwtProvider.class
    })
    static class ParkingOnlyTestApplication {

        @Bean PlatformTransactionManager transactionManager() { return new RollbackableTxManager(); }
        @Bean AdminRepository adminRepository() { return mock(AdminRepository.class); }
        @Bean BranchRepository branchRepository() { return mock(BranchRepository.class); }
        @Bean FloorRepository floorRepository() { return mock(FloorRepository.class); }
        @Bean ZoneRepository zoneRepository() { return mock(ZoneRepository.class); }
        @Bean SeatRepository seatRepository() { return mock(SeatRepository.class); }
        @Bean VehicleRepository vehicleRepository() { return mock(VehicleRepository.class); }
        @Bean ParkingRecordRepository parkingRecordRepository() { return mock(ParkingRecordRepository.class); }
        @Bean WookZoneLayoutV2Repository wookZoneLayoutV2Repository() { return mock(WookZoneLayoutV2Repository.class); }
        @Bean WookParkingOnlyRepository wookParkingOnlyRepository() { return mock(WookParkingOnlyRepository.class); }
    }
}
