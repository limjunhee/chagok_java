package com.example.chagok.admin.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookExitApplyLogEntity;
import com.example.chagok.admin.model.entity.WookExitSessionEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookExitApplyLogRepository;
import com.example.chagok.admin.repository.WookExitSessionRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookExitPersistenceService;
import com.example.chagok.admin.service.WookExitPythonClient;
import com.example.chagok.admin.service.WookExitSeatAvailableEvent;
import com.example.chagok.admin.service.WookExitService;
import com.example.chagok.admin.service.WookExitStorageService;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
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
class WookExitIntegrationTest {

    private static final String BASE = "/api/admin/wook-exit/v1";
    private static final String BOUNDARY = "wook-exit-test-boundary";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-25T12:00:00Z"); // 21:00 KST

    private static final long BRANCH_1_ID = 1L;
    private static final long BRANCH_2_ID = 2L;
    private static final long FLOOR_1_ID = 10L;
    private static final long ZONE_1_ID = 100L;
    private static final long ZONE_2_ID = 200L;
    private static final long ADMIN_1A_ID = 1000L;
    private static final long ADMIN_1B_ID = 1001L;
    private static final long ADMIN_2_ID = 2000L;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final Queue<CapturedPythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();

    private Path storageDir;
    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private ConfigurableApplicationContext app;
    private RollbackableTxManager txManager;
    private EventCaptureListener eventListener;
    private String origin;
    private String admin1AToken;
    private String admin1BToken;
    private String admin2Token;
    private String memberToken;

    private final Map<Long, ZoneEntity> zoneStore = new ConcurrentHashMap<>();
    private final Map<Long, List<SeatEntity>> seatsByZone = new ConcurrentHashMap<>();
    private final Map<Long, SeatEntity> seatStore = new ConcurrentHashMap<>();
    private final Map<Long, VehicleEntity> vehicleStore = new ConcurrentHashMap<>();
    private final Map<Long, ParkingRecordEntity> recordStore = new ConcurrentHashMap<>();
    private final Map<Long, WookZoneLayoutV2Entity> layoutStore = new ConcurrentHashMap<>();
    private final Map<String, WookExitSessionEntity> sessionStore = new ConcurrentHashMap<>();
    private final Map<String, WookExitApplyLogEntity> applyLogStore = new ConcurrentHashMap<>();

    private final AtomicBoolean failNextVehicleClear = new AtomicBoolean(false);
    private final AtomicInteger applyCommitCounter = new AtomicInteger(0);

    private BranchEntity branch1;
    private BranchEntity branch2;
    private ZoneEntity zone1;
    private ZoneEntity zone2;
    private SeatEntity seat101;
    private SeatEntity seat102;
    private SeatEntity seat103ExitingEmpty;
    private VehicleEntity vehicle201;
    private VehicleEntity vehicle202;
    private VehicleEntity vehicle203Exiting;
    private ParkingRecordEntity record501;
    private ParkingRecordEntity record502;
    private ParkingRecordEntity record503Exiting;
    private AdminEntity admin1A;
    private AdminEntity admin1B;
    private AdminEntity admin2;

    @BeforeAll
    void startEnvironment() throws IOException {
        storageDir = Files.createTempDirectory("wook-exit-it-");
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/wook-exit/v1/analyze/stream", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                pythonRequests.add(new CapturedPythonRequest(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        body));
                pythonHandler.handle(exchange);
            }
        });
        pythonServer.start();

        app = new SpringApplicationBuilder(ExitTestApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "--app.wook-exit.read-timeout=PT5S",
                "--app.wook-exit.storage-dir=" + storageDir.toAbsolutePath(),
                "--app.wook-exit.media-retention=PT2H",
                "--app.wook-exit.cleanup-interval=PT1H",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--jwt.expiration-ms=300000");
        txManager = app.getBean(RollbackableTxManager.class);
        eventListener = app.getBean(EventCaptureListener.class);
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");

        JwtProvider jwt = app.getBean(JwtProvider.class);
        admin1AToken = jwt.createToken(ADMIN_1A_ID, LoginUser.ROLE_ADMIN);
        admin1BToken = jwt.createToken(ADMIN_1B_ID, LoginUser.ROLE_ADMIN);
        admin2Token = jwt.createToken(ADMIN_2_ID, LoginUser.ROLE_ADMIN);
        memberToken = jwt.createToken(999L, LoginUser.ROLE_MEMBER);
    }

    @AfterAll
    void stopEnvironment() {
        if (app != null) {
            app.close();
        }
        if (pythonServer != null) {
            pythonServer.stop(0);
        }
        deleteTreeQuietly(storageDir);
    }

    @BeforeEach
    void resetFixtures() throws IOException {
        pythonRequests.clear();
        zoneStore.clear();
        seatsByZone.clear();
        seatStore.clear();
        vehicleStore.clear();
        recordStore.clear();
        layoutStore.clear();
        sessionStore.clear();
        applyLogStore.clear();
        eventListener.events.clear();
        failNextVehicleClear.set(false);
        applyCommitCounter.set(0);
        cleanupDirectory(storageDir);

        branch1 = BranchEntity.builder().branchId(BRANCH_1_ID).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        branch2 = BranchEntity.builder().branchId(BRANCH_2_ID).branchCode("PG002").name("판교점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();

        FloorEntity floor1 = FloorEntity.builder().floorId(FLOOR_1_ID).branch(branch1).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        FloorEntity floor2 = FloorEntity.builder().floorId(20L).branch(branch2).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();

        zone1 = new ZoneEntity(floor1, "A", "A구역");
        ReflectionTestUtils.setField(zone1, "zoneId", ZONE_1_ID);
        zone2 = new ZoneEntity(floor2, "B", "B구역");
        ReflectionTestUtils.setField(zone2, "zoneId", ZONE_2_ID);
        zoneStore.put(ZONE_1_ID, zone1);
        zoneStore.put(ZONE_2_ID, zone2);

        // seat101: OCCUPIED, active=false (관리자 사용금지 설정 보존 검증용!)
        seat101 = new SeatEntity(zone1, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat101, "seatId", 101L);
        seat101.changeActive(false);
        seat101.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 25, 19, 0));

        // seat102: OCCUPIED, active=true
        seat102 = new SeatEntity(zone1, "A-02", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat102, "seatId", 102L);
        seat102.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 25, 19, 30));

        // seat103ExitingEmpty: EMPTY, 기존 EXITING 기록의 과거 seat_id로 남아있지만 빈 면으로 취급되어야 함!
        seat103ExitingEmpty = new SeatEntity(zone1, "A-03", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat103ExitingEmpty, "seatId", 103L);
        seat103ExitingEmpty.updateOccupancy(OccupancyStatus.EMPTY, LocalDateTime.of(2026, 12, 25, 20, 0));

        seatsByZone.put(ZONE_1_ID, List.of(seat101, seat102, seat103ExitingEmpty));
        seatStore.put(101L, seat101);
        seatStore.put(102L, seat102);
        seatStore.put(103L, seat103ExitingEmpty);

        vehicle201 = new VehicleEntity("12가3456", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(vehicle201, "vehicleId", 201L);
        ReflectionTestUtils.setField(vehicle201, "seat", seat101);

        vehicle202 = new VehicleEntity("34나5678", null, VehicleType.EV);
        ReflectionTestUtils.setField(vehicle202, "vehicleId", 202L);
        ReflectionTestUtils.setField(vehicle202, "seat", seat102);

        vehicle203Exiting = new VehicleEntity("56다7890", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(vehicle203Exiting, "vehicleId", 203L);
        ReflectionTestUtils.setField(vehicle203Exiting, "seat", null); // 이미 면 이탈

        vehicleStore.put(201L, vehicle201);
        vehicleStore.put(202L, vehicle202);
        vehicleStore.put(203L, vehicle203Exiting);

        record501 = ParkingRecordEntity.builder()
                .recordId(501L)
                .branch(branch1)
                .seat(seat101)
                .vehicle(vehicle201)
                .entryTime(LocalDateTime.of(2026, 12, 25, 19, 0))
                .exitTime(null)
                .status(RecordStatus.PARKED)
                .feeAmount(null)
                .paymentState(PaymentState.UNPAID)
                .build();

        record502 = ParkingRecordEntity.builder()
                .recordId(502L)
                .branch(branch1)
                .seat(seat102)
                .vehicle(vehicle202)
                .entryTime(LocalDateTime.of(2026, 12, 25, 19, 30))
                .exitTime(null)
                .status(RecordStatus.PARKED)
                .feeAmount(3000)
                .paymentState(PaymentState.PAID)
                .build();

        // 기존 EXITING 기록: exit_time=NULL, seat=seat103ExitingEmpty (과거 이력 보존), 초기 주차 차량에서 제외돼야 함!
        record503Exiting = ParkingRecordEntity.builder()
                .recordId(503L)
                .branch(branch1)
                .seat(seat103ExitingEmpty)
                .vehicle(vehicle203Exiting)
                .entryTime(LocalDateTime.of(2026, 12, 25, 18, 0))
                .exitTime(null)
                .status(RecordStatus.EXITING)
                .build();

        recordStore.put(501L, record501);
        recordStore.put(502L, record502);
        recordStore.put(503L, record503Exiting);

        layoutStore.put(ZONE_1_ID, WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_1_ID)
                .referenceWidth(800)
                .referenceHeight(720)
                .seatsJson("""
                        [
                          {"seat_id":101,"seat_no":"A-01","canonical_no":"01","polygon":[[0.1,0.2],[0.3,0.2],[0.3,0.4],[0.1,0.4]]},
                          {"seat_id":102,"seat_no":"A-02","canonical_no":"02","polygon":[[0.4,0.2],[0.6,0.2],[0.6,0.4],[0.4,0.4]]},
                          {"seat_id":103,"seat_no":"A-03","canonical_no":"03","polygon":[[0.7,0.2],[0.9,0.2],[0.9,0.4],[0.7,0.4]]}
                        ]
                        """)
                .build());

        admin1A = AdminEntity.builder().adminId(ADMIN_1A_ID).branch(branch1).name("강남A").loginId("a1a").password("x").build();
        admin1B = AdminEntity.builder().adminId(ADMIN_1B_ID).branch(branch1).name("강남B").loginId("a1b").password("x").build();
        admin2 = AdminEntity.builder().adminId(ADMIN_2_ID).branch(branch2).name("판교").loginId("a2").password("x").build();

        wireRepositoryMocks();
    }

    @Test
    void initialLookupExcludesExitingAndRejectsConflictsAndValidatesAuth() throws Exception {
        // 1) Auth checks: member -> 403, other branch admin -> 403, latest when empty -> 204
        assertThat(get(BASE + "/sessions/latest?branchId=1", admin1AToken).statusCode()).isEqualTo(204);
        assertThat(postMultipart(BASE + "/sessions", ZONE_1_ID, "FAKE_VIDEO", memberToken).statusCode()).isEqualTo(403);
        assertThat(postMultipart(BASE + "/sessions", ZONE_1_ID, "FAKE_VIDEO", admin2Token).statusCode()).isEqualTo(403);

        // 2) Duplicate PARKED unexited record on same seat -> 409 INITIAL_DB_CONFLICT
        VehicleEntity extraCar = new VehicleEntity("99하9999", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(extraCar, "vehicleId", 299L);
        vehicleStore.put(299L, extraCar);
        ParkingRecordEntity dupRecord = ParkingRecordEntity.builder()
                .recordId(599L).branch(branch1).seat(seat101).vehicle(extraCar)
                .entryTime(LocalDateTime.of(2026, 12, 25, 20, 10)).exitTime(null).status(RecordStatus.PARKED).build();
        recordStore.put(599L, dupRecord);

        HttpResponse<String> dupRes = postMultipart(BASE + "/sessions", ZONE_1_ID, "FAKE_VIDEO", admin1AToken);
        assertThat(dupRes.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(dupRes.body()).path("code").asString()).isEqualTo("INITIAL_DB_CONFLICT");
        recordStore.remove(599L);
        vehicleStore.remove(299L);

        // 3) Vehicle link conflict (vehicle201 points to seat102 while record501 is on seat101) -> 409
        ReflectionTestUtils.setField(vehicle201, "seat", seat102);
        HttpResponse<String> conflictRes = postMultipart(BASE + "/sessions", ZONE_1_ID, "FAKE_VIDEO", admin1AToken);
        assertThat(conflictRes.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(conflictRes.body()).path("code").asString()).isEqualTo("INITIAL_DB_CONFLICT");
        ReflectionTestUtils.setField(vehicle201, "seat", seat101);

        // 3b) Unresolved UNKNOWN seat -> 409 INITIAL_DB_CONFLICT (must not pass UNKNOWN to Python)
        seat103ExitingEmpty.updateOccupancy(OccupancyStatus.UNKNOWN, null);
        HttpResponse<String> unknownRes = postMultipart(BASE + "/sessions", ZONE_1_ID, "FAKE_VIDEO", admin1AToken);
        assertThat(unknownRes.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(unknownRes.body()).path("code").asString()).isEqualTo("INITIAL_DB_CONFLICT");
        assertThat(jsonMapper.readTree(unknownRes.body()).path("message").asString()).contains("UNKNOWN");
        seat103ExitingEmpty.updateOccupancy(OccupancyStatus.EMPTY, LocalDateTime.of(2026, 12, 25, 20, 0));

        // 3c) Unclear non-PARKED open record (NEEDS_CHECK) on seat -> 409 INITIAL_DB_CONFLICT
        VehicleEntity unclearCar = new VehicleEntity("77사7777", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(unclearCar, "vehicleId", 298L);
        vehicleStore.put(298L, unclearCar);
        ParkingRecordEntity needsCheckRec = ParkingRecordEntity.builder()
                .recordId(598L).branch(branch1).seat(seat103ExitingEmpty).vehicle(unclearCar)
                .entryTime(LocalDateTime.of(2026, 12, 25, 20, 15)).exitTime(null).status(RecordStatus.NEEDS_CHECK).build();
        recordStore.put(598L, needsCheckRec);
        HttpResponse<String> unclearRes = postMultipart(BASE + "/sessions", ZONE_1_ID, "FAKE_VIDEO", admin1AToken);
        assertThat(unclearRes.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(unclearRes.body()).path("code").asString()).isEqualTo("INITIAL_DB_CONFLICT");
        assertThat(jsonMapper.readTree(unclearRes.body()).path("message").asString()).contains("NEEDS_CHECK");
        recordStore.remove(598L);
        vehicleStore.remove(298L);

        // 4) Valid start -> Python exit_context includes A-01, A-02 (PARKED) AND A-03 (EMPTY with nulls, excluding record503 EXITING!)
        pythonHandler = exchange -> {
            String sid = extractField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":1,\"type\":\"initial_validated\",\"video_time_ms\":0,\"data\":{\"matched\":true}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":2,\"type\":\"source_complete\",\"video_time_ms\":1000,\"data\":{\"processed_until_ms\":1000}}");
        };

        HttpResponse<String> created = postMultipart(BASE + "/sessions", ZONE_1_ID, "VIDEO_BYTES_0123456789", admin1AToken);
        assertThat(created.statusCode()).isEqualTo(202);
        JsonNode createdJson = jsonMapper.readTree(created.body());
        String sid = createdJson.path("session_id").asString();
        assertThat(createdJson.path("status").asString()).isEqualTo("VALIDATING");

        JsonNode finalStatus = waitTerminalStatus(sid, admin1AToken);
        assertThat(finalStatus.path("status").asString()).isEqualTo("COMPLETED");

        // Verify exit_context sent to Python
        CapturedPythonRequest req = pythonRequests.poll();
        assertThat(req).isNotNull();
        JsonNode exitCtx = jsonMapper.readTree(extractField(req.body(), "exit_context"));
        assertThat(exitCtx.path("zone_id").asLong()).isEqualTo(ZONE_1_ID);
        assertThat(exitCtx.path("reference_width").asInt()).isEqualTo(800);
        assertThat(exitCtx.path("reference_height").asInt()).isEqualTo(720);
        JsonNode seats = exitCtx.path("seats");
        assertThat(seats).hasSize(3);
        assertThat(seats.get(0).path("seat_id").asLong()).isEqualTo(101L);
        assertThat(seats.get(0).path("parking_record_id").asLong()).isEqualTo(501L);
        assertThat(seats.get(0).path("plate").asString()).isEqualTo("12가3456");
        assertThat(seats.get(0).path("record_status").asString()).isEqualTo("PARKED");

        // seat 103 (had EXITING record 503) MUST be included as EMPTY with null record/vehicle/plate/record_status!
        assertThat(seats.get(2).path("seat_id").asLong()).isEqualTo(103L);
        assertThat(seats.get(2).path("occupancy_status").asString()).isEqualTo("EMPTY");
        assertThat(seats.get(2).path("parking_record_id").isNull()).isTrue();
        assertThat(seats.get(2).path("vehicle_id").isNull()).isTrue();
        assertThat(seats.get(2).path("plate").isNull()).isTrue();
        assertThat(seats.get(2).path("record_status").isNull()).isTrue();

        // Other admin in same branch cannot read session (ownership check)
        assertThat(get(BASE + "/sessions/" + sid, admin1BToken).statusCode()).isEqualTo(403);
    }

    @Test
    void initialStateMismatchStopsAnalysisWithExactMessageAndZeroDbChanges() throws Exception {
        pythonHandler = exchange -> {
            String body = new StringBuilder(pythonRequests.peek().body()).toString();
            String sid = extractField(body, "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":1,\"type\":\"error\",\"video_time_ms\":0,"
                    + "\"data\":{\"code\":\"INITIAL_STATE_MISMATCH\",\"message\":\"raw python mismatch\",\"fatal\":true}}");
        };

        String sid = createSessionExpect202("FAKE_MISMATCH_VIDEO");
        JsonNode status = waitTerminalStatus(sid, admin1AToken);

        assertThat(status.path("status").asString()).isEqualTo("FAILED");
        assertThat(status.path("error").path("code").asString()).isEqualTo("INITIAL_STATE_MISMATCH");
        assertThat(status.path("error").path("message").asString()).isEqualTo("출차영상을 확인해주세요");
        assertThat(status.path("apply_logs")).isEmpty();

        // Zero DB mutations!
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicle201.getSeat()).isEqualTo(seat101);
        assertThat(eventListener.events).isEmpty();
    }

    @Test
    void seatDepartedAppliesAtomicallyBeforeCompletionIsIdempotentPreservesInvariantsAndSupportsUndo() throws Exception {
        CountDownLatch allowFinish = new CountDownLatch(1);
        CountDownLatch departedSent = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String sid = extractField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":1,\"type\":\"initial_validated\",\"video_time_ms\":0,\"data\":{\"matched\":true}}");
            // tracking_frame MUST NOT trigger DB save or seat_state_saved!
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":2,\"type\":\"tracking_frame\",\"video_time_ms\":1000,"
                    + "\"data\":{\"frame_index\":30,\"pts_ms\":1000,\"source_width\":800,\"source_height\":720,\"processed_until_ms\":1000,"
                    + "\"tracks\":[{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"vehicle_id\":201,"
                    + "\"plate\":\"12가3456\",\"original_seat_id\":101,\"original_seat_no\":\"A-01\",\"bbox\":[0.1,0.2,0.3,0.4],"
                    + "\"observed\":true,\"analysis_status\":\"PARKED\",\"confidence\":{\"vehicle_detection\":0.95,\"initial_seat_overlap\":0.88,\"current_seat_overlap\":0.82}}]}}");
            // seat_departed -> automatic atomic DB apply IMMEDIATELY before source_complete!
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":3,\"type\":\"seat_departed\",\"video_time_ms\":4200,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"vehicle_id\":201,"
                    + "\"seat_id\":101,\"detected_video_time_ms\":4200,\"confidence\":{\"vehicle_detection\":0.94,\"initial_seat_overlap\":0.88,\"current_seat_overlap\":0.02}}}");
            // Duplicate seat_departed (different seq, same parking_record_id) -> MUST be idempotent!
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":4,\"type\":\"seat_departed\",\"video_time_ms\":4300,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"vehicle_id\":201,"
                    + "\"seat_id\":101,\"detected_video_time_ms\":4300}}");
            departedSent.countDown();
            try {
                allowFinish.await(10, SECONDS);
            } catch (InterruptedException ignored) {
            }
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":5,\"type\":\"track_disappeared\",\"video_time_ms\":6000,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"seat_id\":101}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":6,\"type\":\"progress\",\"video_time_ms\":7000,"
                    + "\"data\":{\"processed_frames\":210,\"total_frames\":210,\"processed_until_ms\":7000}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":7,\"type\":\"source_complete\",\"video_time_ms\":7000,"
                    + "\"data\":{\"processed_until_ms\":7000,\"duration_ms\":7000}}");
        };

        String videoContent = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        String sid = createSessionExpect202(videoContent);
        assertThat(departedSent.await(5, SECONDS)).isTrue();

        // Wait until automatic DB apply completes WHILE analysis is still running (before source_complete!)
        JsonNode midStatus = waitUntil(sid, admin1AToken, s -> s.path("apply_logs").size() == 1);
        assertThat(midStatus.path("status").asString()).isEqualTo("ANALYZING");
        JsonNode midLog = midStatus.path("apply_logs").get(0);
        String eventId = midLog.path("event_id").asString();
        assertThat(midLog.path("apply_status").asString()).isEqualTo("APPLIED");
        assertThat(midLog.path("can_undo").asBoolean()).isFalse(); // Forbidden while running!

        // Verify immediate DB state BEFORE source_complete:
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.EXITING);
        assertThat(record501.getExitTime()).isNull(); // exit_time MUST remain NULL
        assertThat(record501.getEntryTime()).isEqualTo(LocalDateTime.of(2026, 12, 25, 19, 0)); // entry_time preserved
        assertThat(record501.getSeat()).isEqualTo(seat101); // historical seat_id preserved
        assertThat(record501.getFeeAmount()).isNull();
        assertThat(record501.getPaymentState()).isEqualTo(PaymentState.UNPAID);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(seat101.isActive()).isFalse(); // admin disable flag preserved!
        assertThat(vehicle201.getSeat()).isNull(); // vehicle seat unlinked!
        // Server clock timestamp used (2026-12-25T21:00:00+09:00), NOT video PTS!
        assertThat(seat101.getLastDetectedAt()).isEqualTo(LocalDateTime.of(2026, 12, 25, 21, 0));
        // Domain event fired once after commit!
        assertThat(eventListener.events).hasSize(1);
        assertThat(eventListener.events.get(0).seatId()).isEqualTo(101L);
        assertThat(eventListener.events.get(0).applyEventId()).isEqualTo(eventId);
        // Duplicate seq 4 did NOT apply twice!
        assertThat(applyLogStore).hasSize(1);

        // Undo while ANALYZING MUST be rejected (409 SESSION_NOT_FINISHED)
        HttpResponse<String> midUndo = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId + "/undo",
                "{\"request_id\":\"" + UUID.randomUUID() + "\",\"expected_version\":1}",
                admin1AToken);
        assertThat(midUndo.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(midUndo.body()).path("code").asString()).isEqualTo("SESSION_NOT_FINISHED");

        // Let Python finish
        allowFinish.countDown();
        JsonNode completed = waitTerminalStatus(sid, admin1AToken);
        assertThat(completed.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.path("media_url").asString()).isEqualTo(BASE + "/sessions/" + sid + "/media");
        assertThat(completed.path("timeline_url").asString()).isEqualTo(BASE + "/sessions/" + sid + "/timeline");
        assertThat(completed.path("apply_logs").get(0).path("can_undo").asBoolean()).isTrue();
        assertThat(completed.path("apply_logs").get(0).path("undo_block_reason").isNull()).isTrue();

        // Check latest session restoration (simulates page navigation & return!)
        HttpResponse<String> latestRes = get(BASE + "/sessions/latest?branchId=1", admin1AToken);
        assertThat(latestRes.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(latestRes.body()).path("session_id").asString()).isEqualTo(sid);

        // Check NDJSON events stream replay
        HttpResponse<String> eventsRes = get(BASE + "/sessions/" + sid + "/events?after_seq=0", admin1AToken);
        assertThat(eventsRes.statusCode()).isEqualTo(200);
        List<String> eventTypes = Arrays.stream(eventsRes.body().split("\n"))
                .filter(line -> !line.isBlank())
                .map(line -> jsonMapper.readTree(line).path("type").asString())
                .toList();
        assertThat(eventTypes).containsExactly(
                "initial_validated",
                "tracking_frame",
                "seat_departed",
                "seat_state_saved",
                "track_disappeared",
                "progress",
                "complete");

        // Check media Range / 206 / HEAD / 416
        HttpResponse<String> headRes = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sid + "/media"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
        assertThat(headRes.statusCode()).isEqualTo(200);
        assertThat(headRes.headers().firstValue(HttpHeaders.ACCEPT_RANGES)).contains("bytes");
        assertThat(headRes.headers().firstValue(HttpHeaders.CONTENT_LENGTH)).contains(String.valueOf(videoContent.length()));

        HttpResponse<String> rangeRes = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sid + "/media"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .header(HttpHeaders.RANGE, "bytes=0-9")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
        assertThat(rangeRes.statusCode()).isEqualTo(206);
        assertThat(rangeRes.body()).isEqualTo("0123456789");

        HttpResponse<String> badRangeRes = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sid + "/media"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .header(HttpHeaders.RANGE, "bytes=999-1000")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
        assertThat(badRangeRes.statusCode()).isEqualTo(416);

        // Check timeline JSON before undo
        HttpResponse<String> timelineBefore = get(BASE + "/sessions/" + sid + "/timeline", admin1AToken);
        assertThat(timelineBefore.statusCode()).isEqualTo(200);
        String timelineBodyBefore = timelineBefore.body();
        JsonNode timelineJson = jsonMapper.readTree(timelineBodyBefore);
        assertThat(timelineJson.path("frames")).hasSize(1);
        assertThat(timelineJson.path("events")).hasSize(4); // initial_validated, seat_departed, seat_state_saved, track_disappeared

        // Wrong expected_version -> 409 VERSION_MISMATCH
        HttpResponse<String> badVersionUndo = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId + "/undo",
                "{\"request_id\":\"" + UUID.randomUUID() + "\",\"expected_version\":9}",
                admin1AToken);
        assertThat(badVersionUndo.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(badVersionUndo.body()).path("code").asString()).isEqualTo("VERSION_MISMATCH");

        // Valid single-row Undo!
        String undoReqId = UUID.randomUUID().toString();
        HttpResponse<String> undoRes = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId + "/undo",
                "{\"request_id\":\"" + undoReqId + "\",\"expected_version\":1}",
                admin1AToken);
        assertThat(undoRes.statusCode()).isEqualTo(200);
        JsonNode undoJson = jsonMapper.readTree(undoRes.body());
        assertThat(undoJson.path("event_id").asString()).isEqualTo(eventId);
        assertThat(undoJson.path("version").asInt()).isEqualTo(2);
        assertThat(undoJson.path("apply_status").asString()).isEqualTo("UNDONE");
        assertThat(undoJson.path("undone_at").isNull()).isFalse();
        assertThat(undoJson.path("restored_state").path("record_status").asString()).isEqualTo("PARKED");
        assertThat(undoJson.path("restored_state").path("seat_occupancy_status").asString()).isEqualTo("OCCUPIED");
        assertThat(undoJson.path("restored_state").path("vehicle_seat_id").asLong()).isEqualTo(101L);

        // Verify restored DB state & preserved invariants
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(record501.getExitTime()).isNull();
        assertThat(record501.getEntryTime()).isEqualTo(LocalDateTime.of(2026, 12, 25, 19, 0));
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(seat101.isActive()).isFalse(); // active setting preserved!
        assertThat(vehicle201.getSeat()).isEqualTo(seat101);

        // Idempotent duplicate Undo with same request_id -> 200 OK
        HttpResponse<String> dupUndoRes = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId + "/undo",
                "{\"request_id\":\"" + undoReqId + "\",\"expected_version\":1}",
                admin1AToken);
        assertThat(dupUndoRes.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(dupUndoRes.body()).path("apply_status").asString()).isEqualTo("UNDONE");

        // Original timeline file MUST remain immutable after undo!
        HttpResponse<String> timelineAfter = get(BASE + "/sessions/" + sid + "/timeline", admin1AToken);
        assertThat(timelineAfter.statusCode()).isEqualTo(200);
        assertThat(timelineAfter.body()).isEqualTo(timelineBodyBefore);

        // Playback / seek / events replay after undo MUST NOT re-apply departure!
        assertThat(get(BASE + "/sessions/" + sid + "/events?after_seq=0", admin1AToken).body())
                .contains("\"type\":\"seat_undo_saved\"");
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicle201.getSeat()).isEqualTo(seat101);
    }

    @Test
    void undoDetectsConflictsWithoutOverwriting() throws Exception {
        pythonHandler = exchange -> {
            String sid = extractField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":1,\"type\":\"initial_validated\",\"video_time_ms\":0,\"data\":{\"matched\":true}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":2,\"type\":\"seat_departed\",\"video_time_ms\":2000,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"vehicle_id\":201,\"seat_id\":101,\"detected_video_time_ms\":2000}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":3,\"type\":\"seat_departed\",\"video_time_ms\":3000,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-2\",\"track_id\":\"t-2\",\"parking_record_id\":502,\"vehicle_id\":202,\"seat_id\":102,\"detected_video_time_ms\":3000}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":4,\"type\":\"source_complete\",\"video_time_ms\":4000,\"data\":{\"processed_until_ms\":4000}}");
        };

        String sid = createSessionExpect202("CONFLICT_VIDEO");
        JsonNode completed = waitTerminalStatus(sid, admin1AToken);
        assertThat(completed.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.path("apply_logs")).hasSize(2);

        String eventId1 = completed.path("apply_logs").get(0).path("event_id").asString();
        String eventId2 = completed.path("apply_logs").get(1).path("event_id").asString();

        // Conflict 1: vehicle 201 already finally exited (EXITED + exit_time set)
        record501.setExitTime(LocalDateTime.of(2026, 12, 25, 21, 5));
        record501.setStatus(RecordStatus.EXITED);

        HttpResponse<String> exitedUndo = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId1 + "/undo",
                "{\"request_id\":\"" + UUID.randomUUID() + "\",\"expected_version\":1}",
                admin1AToken);
        assertThat(exitedUndo.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(exitedUndo.body()).path("code").asString()).isEqualTo("VEHICLE_ALREADY_EXITED");
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.EXITED); // NOT overwritten!

        // Conflict 2: another vehicle now occupies seat 102
        VehicleEntity newCar = new VehicleEntity("88마8888", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(newCar, "vehicleId", 288L);
        ReflectionTestUtils.setField(newCar, "seat", seat102);
        vehicleStore.put(288L, newCar);
        seat102.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 25, 21, 6));

        HttpResponse<String> occupiedUndo = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId2 + "/undo",
                "{\"request_id\":\"" + UUID.randomUUID() + "\",\"expected_version\":1}",
                admin1AToken);
        assertThat(occupiedUndo.statusCode()).isEqualTo(409);
        assertThat(record502.getStatus()).isEqualTo(RecordStatus.EXITING); // NOT overwritten!
        assertThat(newCar.getSeat()).isEqualTo(seat102); // other car NOT unlinked!

        // GET /sessions/{id} reflects can_undo=false with explicit block reasons for both
        JsonNode statusAfterConflicts = jsonMapper.readTree(get(BASE + "/sessions/" + sid, admin1AToken).body());
        assertThat(statusAfterConflicts.path("apply_logs").get(0).path("can_undo").asBoolean()).isFalse();
        assertThat(statusAfterConflicts.path("apply_logs").get(0).path("undo_block_reason").asString()).isNotBlank();
        assertThat(statusAfterConflicts.path("apply_logs").get(1).path("can_undo").asBoolean()).isFalse();
        assertThat(statusAfterConflicts.path("apply_logs").get(1).path("undo_block_reason").asString()).isNotBlank();
    }

    @Test
    void transactionFailureAndArbitraryPythonIdsRollBackCleanlyAndMarkSessionFailed() throws Exception {
        failNextVehicleClear.set(true);

        pythonHandler = exchange -> {
            String sid = extractField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":1,\"type\":\"initial_validated\",\"video_time_ms\":0,\"data\":{\"matched\":true}}");
            // 1) Arbitrary Python IDs not in snapshot -> SNAPSHOT_MISMATCH, zero DB change!
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":2,\"type\":\"seat_departed\",\"video_time_ms\":1000,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-fake\",\"track_id\":\"t-9\",\"parking_record_id\":999,\"vehicle_id\":999,\"seat_id\":101,\"detected_video_time_ms\":1000}}");
            // 2) Valid snapshot IDs, but vehicle clear fails -> full transaction rollback!
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":3,\"type\":\"seat_departed\",\"video_time_ms\":2000,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"vehicle_id\":201,\"seat_id\":101,\"detected_video_time_ms\":2000}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":4,\"type\":\"source_complete\",\"video_time_ms\":3000,\"data\":{\"processed_until_ms\":3000}}");
        };

        String sid = createSessionExpect202("ROLLBACK_VIDEO");
        JsonNode status = waitTerminalStatus(sid, admin1AToken);

        // Must NOT report COMPLETED when DB apply failed!
        assertThat(status.path("status").asString()).isEqualTo("FAILED");
        assertThat(status.path("error").path("code").asString()).isEqualTo("PARTIAL_DB_APPLY_FAILED");

        // Record, seat, and vehicle MUST remain untouched (rolled back cleanly)!
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicle201.getSeat()).isEqualTo(seat101);
        // Domain event MUST NOT fire on rollback!
        assertThat(eventListener.events).isEmpty();

        HttpResponse<String> eventsRes = get(BASE + "/sessions/" + sid + "/events?after_seq=0", admin1AToken);
        assertThat(eventsRes.body()).contains("\"type\":\"seat_state_save_failed\"");
        assertThat(eventsRes.body()).doesNotContain("\"type\":\"seat_state_saved\"");
    }

    @Test
    void pageNavigationDisconnectDoesNotCancelAndExplicitCancelPreservesCommittedLogsForUndo() throws Exception {
        CountDownLatch holdStream = new CountDownLatch(1);
        CountDownLatch firstApplied = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String sid = extractField(pythonRequests.peek().body(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":1,\"type\":\"initial_validated\",\"video_time_ms\":0,\"data\":{\"matched\":true}}");
            writeLine(exchange, "{\"session_id\":\"" + sid + "\",\"seq\":2,\"type\":\"seat_departed\",\"video_time_ms\":1500,"
                    + "\"data\":{\"analysis_vehicle_id\":\"v-1\",\"track_id\":\"t-1\",\"parking_record_id\":501,\"vehicle_id\":201,\"seat_id\":101,\"detected_video_time_ms\":1500}}");
            firstApplied.countDown();
            try {
                holdStream.await(10, SECONDS);
            } catch (InterruptedException ignored) {
            }
        };

        String sid = createSessionExpect202("CANCEL_TEST_VIDEO");
        assertThat(firstApplied.await(5, SECONDS)).isTrue();
        waitUntil(sid, admin1AToken, s -> s.path("apply_logs").size() == 1);

        // 1) Open events stream and close it abruptly (simulating page navigation away)
        HttpResponse<InputStream> streamResp = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sid + "/events?after_seq=0"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader br = new BufferedReader(new InputStreamReader(streamResp.body(), UTF_8))) {
            assertThat(br.readLine()).contains("initial_validated");
        } // closed!

        Thread.sleep(150);
        // Analysis MUST still be ANALYZING (NOT canceled by GET disconnect!)
        JsonNode stillRunning = jsonMapper.readTree(get(BASE + "/sessions/" + sid, admin1AToken).body());
        assertThat(stillRunning.path("status").asString()).isEqualTo("ANALYZING");

        // 2) Explicit cancel -> stops upstream, does NOT secretly undo committed record501,
        //    and once terminated exposes can_undo=true so admin can explicitly undo!
        HttpResponse<String> cancelRes = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sid + "/cancel"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
        assertThat(cancelRes.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(cancelRes.body()).path("status").asString()).isEqualTo("CANCELED");
        holdStream.countDown();

        JsonNode canceledStatus = waitUntil(sid, admin1AToken,
                s -> "CANCELED".equals(s.path("status").asString())
                        && s.path("apply_logs").size() == 1
                        && s.path("apply_logs").get(0).path("can_undo").asBoolean());
        // Already committed DB change was preserved (not secretly rolled back!)
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.EXITING);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);

        // Admin can explicitly undo the committed log from the canceled session
        String eventId = canceledStatus.path("apply_logs").get(0).path("event_id").asString();
        HttpResponse<String> undoAfterCancel = postJson(
                BASE + "/sessions/" + sid + "/events/" + eventId + "/undo",
                "{\"request_id\":\"" + UUID.randomUUID() + "\",\"expected_version\":1}",
                admin1AToken);
        assertThat(undoAfterCancel.statusCode()).isEqualTo(200);
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicle201.getSeat()).isEqualTo(seat101);

        // Undone event MUST NEVER be re-applied even if applySeatDeparted is invoked again with a new source_seq!
        WookExitPersistenceService persistence = app.getBean(WookExitPersistenceService.class);
        var reattempt = persistence.applySeatDeparted(new WookExitPersistenceService.ApplyDepartureCommand(
                sid, BRANCH_1_ID, FLOOR_1_ID, ZONE_1_ID,
                "v-1", "t-1", 999L, "seq:999:rec:501",
                501L, 201L, 101L, 1500L, null));
        assertThat(reattempt.applied()).isFalse();
        assertThat(reattempt.duplicate()).isTrue();
        assertThat(record501.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicle201.getSeat()).isEqualTo(seat101);
    }

    @Test
    void reconcileUnknownSeatsDeterminesOccupiedEmptyAndReportsConflictsWithoutAutoFixing() {
        // 1) seat101: UNKNOWN with valid 1 PARKED open record + matching vehicle201.seat -> OCCUPIED
        seat101.updateOccupancy(OccupancyStatus.UNKNOWN, null);
        // 2) seat103ExitingEmpty: UNKNOWN with only historical EXITING record (and no vehicle link) -> EMPTY
        seat103ExitingEmpty.updateOccupancy(OccupancyStatus.UNKNOWN, null);
        // 3) seat102: UNKNOWN with PARKED record BUT vehicle202 unlinked (conflict!) -> stays UNKNOWN + conflict reason
        seat102.updateOccupancy(OccupancyStatus.UNKNOWN, null);
        ReflectionTestUtils.setField(vehicle202, "seat", null);

        // 4) seat104: UNKNOWN with NEEDS_CHECK open record -> stays UNKNOWN + UNCLEAR_RECORD_STATUS
        SeatEntity seat104 = new SeatEntity(zone1, "A-04", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat104, "seatId", 104L);
        seat104.updateOccupancy(OccupancyStatus.UNKNOWN, null);
        seatStore.put(104L, seat104);
        VehicleEntity car4 = new VehicleEntity("44라4444", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(car4, "vehicleId", 204L);
        vehicleStore.put(204L, car4);
        ParkingRecordEntity needsCheckRec = ParkingRecordEntity.builder()
                .recordId(504L).branch(branch1).seat(seat104).vehicle(car4)
                .entryTime(LocalDateTime.of(2026, 12, 25, 20, 5)).exitTime(null).status(RecordStatus.NEEDS_CHECK).build();
        recordStore.put(504L, needsCheckRec);

        // 5) seat105: UNKNOWN with only ended EXITED historical record -> EMPTY
        SeatEntity seat105 = new SeatEntity(zone1, "A-05", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat105, "seatId", 105L);
        seat105.updateOccupancy(OccupancyStatus.UNKNOWN, null);
        seatStore.put(105L, seat105);
        ParkingRecordEntity exitedHist = ParkingRecordEntity.builder()
                .recordId(505L).branch(branch1).seat(seat105).vehicle(car4)
                .entryTime(LocalDateTime.of(2026, 12, 24, 10, 0))
                .exitTime(LocalDateTime.of(2026, 12, 24, 12, 0))
                .status(RecordStatus.EXITED).build();
        recordStore.put(505L, exitedHist);

        WookExitPersistenceService persistence = app.getBean(WookExitPersistenceService.class);
        var report = persistence.reconcileUnknownSeats(ZONE_1_ID);

        assertThat(report.totalScanned()).isEqualTo(5);
        assertThat(report.updatedToOccupied()).isEqualTo(1);
        assertThat(report.updatedToEmpty()).isEqualTo(2);
        assertThat(report.conflictCount()).isEqualTo(2);

        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(seat103ExitingEmpty.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(seat105.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);

        // Conflicts MUST remain UNKNOWN with specific conflict codes/reasons!
        assertThat(seat102.getOccupancyStatus()).isEqualTo(OccupancyStatus.UNKNOWN);
        assertThat(seat104.getOccupancyStatus()).isEqualTo(OccupancyStatus.UNKNOWN);
        assertThat(report.conflicts())
                .extracting(WookExitPersistenceService.UnknownSeatConflict::code)
                .containsExactlyInAnyOrder("VEHICLE_SEAT_MISMATCH", "UNCLEAR_RECORD_STATUS");
    }

    // --- Helpers ---

    private String createSessionExpect202(String videoBody) throws Exception {
        HttpResponse<String> res = postMultipart(BASE + "/sessions", ZONE_1_ID, videoBody, admin1AToken);
        assertThat(res.statusCode()).isEqualTo(202);
        return jsonMapper.readTree(res.body()).path("session_id").asString();
    }

    private JsonNode waitTerminalStatus(String sessionId, String token) throws Exception {
        waitUntil(sessionId, token, s -> {
            String st = s.path("status").asString();
            return "COMPLETED".equals(st) || "FAILED".equals(st) || "CANCELED".equals(st);
        });
        // 상태가 먼저 COMPLETED로 바뀌고 분석 스레드는 조금 뒤에 끝난다 (그 전에는 되돌리기 불가)
        // 이벤트 스트림은 스레드가 끝나야 닫히므로, 다 받은 뒤 상태를 다시 조회한다
        assertThat(get(BASE + "/sessions/" + sessionId + "/events?after_seq=0", token).statusCode()).isEqualTo(200);
        return waitUntil(sessionId, token, s -> true);
    }

    private JsonNode waitUntil(String sessionId, String token, java.util.function.Predicate<JsonNode> pred) throws Exception {
        long deadline = System.currentTimeMillis() + 8_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> res = get(BASE + "/sessions/" + sessionId, token);
            if (res.statusCode() == 200) {
                last = jsonMapper.readTree(res.body());
                if (pred.test(last)) {
                    return last;
                }
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Condition not met in time. Last status: " + last);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .GET().build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postJson(String path, String jsonBody, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postMultipart(String path, long zoneId, String videoContent, String token) throws Exception {
        String body = "--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"zoneId\"\r\n\r\n"
                + zoneId + "\r\n"
                + "--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"exit.mp4\"\r\n"
                + "Content-Type: video/mp4\r\n\r\n"
                + videoContent + "\r\n"
                + "--" + BOUNDARY + "--\r\n";
        return http.send(HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofString(body, UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private void wireRepositoryMocks() {
        AdminRepository adminRepo = app.getBean(AdminRepository.class);
        ZoneRepository zoneRepo = app.getBean(ZoneRepository.class);
        SeatRepository seatRepo = app.getBean(SeatRepository.class);
        VehicleRepository vehicleRepo = app.getBean(VehicleRepository.class);
        ParkingRecordRepository recordRepo = app.getBean(ParkingRecordRepository.class);
        WookZoneLayoutV2Repository layoutRepo = app.getBean(WookZoneLayoutV2Repository.class);
        WookExitSessionRepository sessionRepo = app.getBean(WookExitSessionRepository.class);
        WookExitApplyLogRepository applyLogRepo = app.getBean(WookExitApplyLogRepository.class);
        NotificationService notificationService = app.getBean(NotificationService.class);

        reset(adminRepo, zoneRepo, seatRepo, vehicleRepo, recordRepo, layoutRepo, sessionRepo, applyLogRepo, notificationService);

        when(adminRepo.findById(ADMIN_1A_ID)).thenReturn(Optional.of(admin1A));
        when(adminRepo.findById(ADMIN_1B_ID)).thenReturn(Optional.of(admin1B));
        when(adminRepo.findById(ADMIN_2_ID)).thenReturn(Optional.of(admin2));

        when(zoneRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(zoneStore.get(inv.getArgument(0))));
        when(seatRepo.findAllByZone_ZoneId(anyLong())).thenAnswer(inv -> seatsByZone.getOrDefault(inv.getArgument(0), List.of()));
        when(seatRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.saveAndFlush(any(SeatEntity.class))).thenAnswer(inv -> {
            SeatEntity s = inv.getArgument(0);
            txManager.recordSeatMutation(s);
            seatStore.put(s.getSeatId(), s);
            return s;
        });

        when(vehicleRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(vehicleStore.get(inv.getArgument(0))));

        when(recordRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(recordStore.get(inv.getArgument(0))));
        when(recordRepo.findOpenRecordsBySeat(anyLong())).thenAnswer(inv -> {
            Long sid = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getSeat() != null && sid.equals(r.getSeat().getSeatId())
                            && r.getExitTime() == null
                            && r.getStatus() != RecordStatus.EXITING)
                    .toList();
        });
        when(recordRepo.saveAndFlush(any(ParkingRecordEntity.class))).thenAnswer(inv -> {
            ParkingRecordEntity r = inv.getArgument(0);
            txManager.recordParkingMutation(r);
            recordStore.put(r.getRecordId(), r);
            return r;
        });

        when(layoutRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(layoutStore.get(inv.getArgument(0))));

        when(sessionRepo.saveAndFlush(any(WookExitSessionEntity.class))).thenAnswer(inv -> {
            WookExitSessionEntity e = inv.getArgument(0);
            sessionStore.put(e.getSessionId(), e);
            return e;
        });
        when(sessionRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(sessionStore.get(inv.getArgument(0))));
        when(sessionRepo.findFirstByAdminIdAndBranchIdOrderByCreatedAtDesc(anyLong(), anyLong())).thenAnswer(inv -> {
            Long aid = inv.getArgument(0);
            Long bid = inv.getArgument(1);
            return sessionStore.values().stream()
                    .filter(s -> aid.equals(s.getAdminId()) && bid.equals(s.getBranchId()))
                    .max(Comparator.comparing(WookExitSessionEntity::getCreatedAt));
        });
        when(sessionRepo.findSessionsWithExpiredMedia(any())).thenReturn(List.of());
        when(sessionRepo.findFinishedSessionsWithMediaOldestFirst()).thenReturn(List.of());

        when(applyLogRepo.saveAndFlush(any(WookExitApplyLogEntity.class))).thenAnswer(inv -> {
            WookExitApplyLogEntity l = inv.getArgument(0);
            txManager.recordLogMutation(l, applyLogStore);
            applyLogStore.put(l.getEventId(), l);
            return l;
        });
        when(applyLogRepo.findAllBySessionIdOrderByAppliedAtAscSourceSeqAsc(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            return applyLogStore.values().stream()
                    .filter(l -> sid.equals(l.getSessionId()))
                    .sorted(Comparator.comparing(WookExitApplyLogEntity::getAppliedAt)
                            .thenComparingLong(WookExitApplyLogEntity::getSourceSeq))
                    .toList();
        });
        when(applyLogRepo.findBySessionIdAndEventIdForUpdate(anyString(), anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            String eid = inv.getArgument(1);
            WookExitApplyLogEntity l = applyLogStore.get(eid);
            return (l != null && sid.equals(l.getSessionId())) ? Optional.of(l) : Optional.empty();
        });
        when(applyLogRepo.findBySessionIdAndSourceSeq(anyString(), anyLong())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            long seq = inv.getArgument(1);
            return applyLogStore.values().stream()
                    .filter(l -> sid.equals(l.getSessionId()) && l.getSourceSeq() == seq)
                    .findFirst();
        });
        when(applyLogRepo.findBySessionIdAndSourceEventKey(anyString(), anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            String key = inv.getArgument(1);
            return applyLogStore.values().stream()
                    .filter(l -> sid.equals(l.getSessionId()) && key.equals(l.getSourceEventKey()))
                    .findFirst();
        });
        when(applyLogRepo.findActiveOrUndoneBySessionAndRecord(anyString(), anyLong())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            Long rid = inv.getArgument(1);
            return applyLogStore.values().stream()
                    .filter(l -> sid.equals(l.getSessionId()) && rid.equals(l.getParkingRecordId())
                            && (WookExitApplyLogEntity.STATUS_APPLIED.equals(l.getApplyStatus())
                                    || WookExitApplyLogEntity.STATUS_UNDONE.equals(l.getApplyStatus())))
                    .findFirst();
        });
        when(applyLogRepo.findPhysicallyOccupyingOpenRecordsBySeatIds(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getSeat() != null && ids.contains(r.getSeat().getSeatId())
                            && r.getExitTime() == null
                            && r.getStatus() != RecordStatus.EXITING)
                    .toList();
        });
        when(applyLogRepo.findNonRetiredUnknownSeatsForUpdate(any())).thenAnswer(inv -> {
            Long zid = inv.getArgument(0);
            return seatStore.values().stream()
                    .filter(s -> !s.isRetired() && s.getOccupancyStatus() == OccupancyStatus.UNKNOWN
                            && (zid == null || zid.equals(s.getZone().getZoneId())))
                    .sorted(Comparator.comparing(SeatEntity::getSeatId))
                    .toList();
        });
        when(applyLogRepo.countOpenParkedRecordsByVehicleIds(anyCollection())).thenAnswer(inv -> {
            Collection<Long> vids = inv.getArgument(0);
            Map<Long, Long> counts = new java.util.HashMap<>();
            for (ParkingRecordEntity r : recordStore.values()) {
                if (r.getExitTime() == null && r.getStatus() == RecordStatus.PARKED
                        && r.getVehicle() != null && vids.contains(r.getVehicle().getVehicleId())) {
                    counts.merge(r.getVehicle().getVehicleId(), 1L, Long::sum);
                }
            }
            return counts.entrySet().stream()
                    .map(e -> new Object[]{e.getKey(), e.getValue()})
                    .toList();
        });
        when(applyLogRepo.findVehiclesPointingToSeats(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return vehicleStore.values().stream()
                    .filter(v -> v.getSeat() != null && ids.contains(v.getSeat().getSeatId()))
                    .toList();
        });
        when(applyLogRepo.findVehicleByIdForUpdate(anyLong())).thenAnswer(inv ->
                Optional.ofNullable(vehicleStore.get(inv.getArgument(0))));
        when(applyLogRepo.findParkingRecordByIdForUpdate(anyLong())).thenAnswer(inv ->
                Optional.ofNullable(recordStore.get(inv.getArgument(0))));
        when(applyLogRepo.clearVehicleSeatIfMatching(anyLong(), anyLong(), any(LocalDateTime.class))).thenAnswer(inv -> {
            if (failNextVehicleClear.compareAndSet(true, false)) {
                return 0; // Simulate concurrent vehicle change -> forces rollback!
            }
            Long vid = inv.getArgument(0);
            Long sid = inv.getArgument(1);
            VehicleEntity v = vehicleStore.get(vid);
            if (v != null && v.getSeat() != null && sid.equals(v.getSeat().getSeatId())) {
                ReflectionTestUtils.setField(v, "seat", null);
                applyCommitCounter.incrementAndGet();
                return 1;
            }
            return 0;
        });
        when(applyLogRepo.restoreVehicleSeatIfUnlinked(anyLong(), any(SeatEntity.class), any(LocalDateTime.class))).thenAnswer(inv -> {
            Long vid = inv.getArgument(0);
            SeatEntity s = inv.getArgument(1);
            VehicleEntity v = vehicleStore.get(vid);
            if (v != null && v.getSeat() == null) {
                ReflectionTestUtils.setField(v, "seat", s);
                return 1;
            }
            return 0;
        });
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

    private static void cleanupDirectory(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void deleteTreeQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private record CapturedPythonRequest(String method, String path, String contentType, String body) {
    }

    static class EventCaptureListener {
        final List<WookExitSeatAvailableEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        public void onSeatAvailable(WookExitSeatAvailableEvent event) {
            events.add(event);
        }
    }

    /**
     * In-memory rollbackable PlatformTransactionManager for unit/integration testing
     * true atomicity (rolls back mutated entity fields on transaction failure!).
     */
    static class RollbackableTxManager extends AbstractPlatformTransactionManager {

        private final ThreadLocal<List<Runnable>> rollbackActions = new ThreadLocal<>();

        RollbackableTxManager() {
            setTransactionSynchronization(SYNCHRONIZATION_ALWAYS);
        }

        void recordParkingMutation(ParkingRecordEntity r) {
            List<Runnable> actions = rollbackActions.get();
            if (actions != null) {
                // Capture BEFORE state via simple reset on rollback (in test, record501 starts as PARKED)
                actions.add(() -> r.setStatus(RecordStatus.PARKED));
            }
        }

        void recordSeatMutation(SeatEntity s) {
            List<Runnable> actions = rollbackActions.get();
            if (actions != null) {
                LocalDateTime prevDetected = s.getLastDetectedAt();
                actions.add(() -> s.updateOccupancy(OccupancyStatus.OCCUPIED, prevDetected));
            }
        }

        void recordLogMutation(WookExitApplyLogEntity l, Map<String, WookExitApplyLogEntity> store) {
            List<Runnable> actions = rollbackActions.get();
            if (actions != null) {
                String id = l.getEventId();
                actions.add(() -> store.remove(id));
            }
        }

        @Override
        protected Object doGetTransaction() throws TransactionException {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
            if (!definition.isReadOnly()) {
                rollbackActions.set(new ArrayList<>());
            }
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
            rollbackActions.remove();
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
            List<Runnable> actions = rollbackActions.get();
            rollbackActions.remove();
            if (actions != null) {
                for (int i = actions.size() - 1; i >= 0; i--) {
                    actions.get(i).run();
                }
            }
        }
    }

    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import({
            WookExitController.class,
            WookExitService.class,
            WookExitPersistenceService.class,
            WookExitStorageService.class,
            WookExitPythonClient.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class ExitTestApplication {
        @Bean Clock clock() { return Clock.fixed(FIXED_INSTANT, SEOUL); }
        @Bean RollbackableTxManager transactionManager() { return new RollbackableTxManager(); }
        @Bean EventCaptureListener eventCaptureListener() { return new EventCaptureListener(); }
        @Bean AdminRepository adminRepository() { return mock(AdminRepository.class); }
        @Bean ZoneRepository zoneRepository() { return mock(ZoneRepository.class); }
        @Bean SeatRepository seatRepository() { return mock(SeatRepository.class); }
        @Bean VehicleRepository vehicleRepository() { return mock(VehicleRepository.class); }
        @Bean ParkingRecordRepository parkingRecordRepository() { return mock(ParkingRecordRepository.class); }
        @Bean WookZoneLayoutV2Repository wookZoneLayoutV2Repository() { return mock(WookZoneLayoutV2Repository.class); }
        @Bean WookExitSessionRepository wookExitSessionRepository() { return mock(WookExitSessionRepository.class); }
        @Bean WookExitApplyLogRepository wookExitApplyLogRepository() { return mock(WookExitApplyLogRepository.class); }
        @Bean NotificationService notificationService() { return mock(NotificationService.class); }
    }
}
