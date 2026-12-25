package com.example.chagok.admin.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookAnalysisResultV2Repository;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookLiveAnalysisSaveService;
import com.example.chagok.admin.service.WookLiveAnalysisService;
import com.example.chagok.admin.service.WookLiveAnalysisStorageService;
import com.example.chagok.admin.service.WookLivePythonClient;
import com.example.chagok.admin.service.WookLiveZoneContextService;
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
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class WookLiveAnalysisIntegrationTest {

    private static final String BASE = "/api/admin/wook-live-analysis/v1";
    private static final String BOUNDARY = "wook-live-test-boundary";
    private static final long BRANCH_1_ID = 1L;
    private static final long BRANCH_2_ID = 2L;
    private static final long ZONE_1_ID = 10L;
    private static final long ZONE_2_ID = 20L;
    private static final long ADMIN_1A_ID = 100L;
    private static final long ADMIN_1B_ID = 101L;
    private static final long ADMIN_2_ID = 200L;

    private Path tempDir;
    private Path storageDir;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final Queue<CapturedPythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<String> currentRequestBody = new ThreadLocal<>();

    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private ConfigurableApplicationContext app;
    private ControllableTxManager txManager;
    private String origin;
    private String admin1AToken;
    private String admin1BToken;
    private String admin2Token;
    private String memberToken;

    private final Map<Long, WookZoneLayoutV2Entity> layoutStore = new ConcurrentHashMap<>();
    private final Map<Long, List<SeatEntity>> seatsByZone = new ConcurrentHashMap<>();
    private final Map<Long, SeatEntity> seatByIdStore = new ConcurrentHashMap<>();
    private final Map<Long, VehicleEntity> vehicleStore = new ConcurrentHashMap<>();
    private final Map<Long, ParkingRecordEntity> recordStore = new ConcurrentHashMap<>();
    private final Map<Long, Long> vehicleSeatLinks = new ConcurrentHashMap<>();
    private final AtomicLong vehicleIdSeq = new AtomicLong(1000);
    private final AtomicLong recordIdSeq = new AtomicLong(5000);

    private BranchEntity branch1;
    private BranchEntity branch2;
    private ZoneEntity zone1;
    private ZoneEntity zone2;
    private SeatEntity seat101;
    private SeatEntity seat102;
    private SeatEntity seat103Inactive;
    private SeatEntity seat201;
    private AdminEntity admin1A;
    private AdminEntity admin1B;
    private AdminEntity admin2;

    @BeforeAll
    void startEnvironment() throws IOException {
        tempDir = Files.createTempDirectory("wook-live-it-");
        storageDir = Files.createTempDirectory("wook-live-storage-it-");
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/wook-live-analysis/v1/", exchange -> {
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

        app = bootApp(20_000, 4, tempDir, storageDir, "PT30M");
        txManager = app.getBean(ControllableTxManager.class);
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");

        JwtProvider jwt = app.getBean(JwtProvider.class);
        admin1AToken = jwt.createToken(ADMIN_1A_ID, LoginUser.ROLE_ADMIN);
        admin1BToken = jwt.createToken(ADMIN_1B_ID, LoginUser.ROLE_ADMIN);
        admin2Token = jwt.createToken(ADMIN_2_ID, LoginUser.ROLE_ADMIN);
        memberToken = jwt.createToken(999L, LoginUser.ROLE_MEMBER);
    }

    private ConfigurableApplicationContext bootApp(
            int maxEventsPerSession, int maxActiveSessions, Path tempPath) throws IOException {
        Path isolatedStorage = Files.createTempDirectory(tempPath, "storage-");
        return bootApp(maxEventsPerSession, maxActiveSessions, tempPath, isolatedStorage, "PT30M");
    }

    private ConfigurableApplicationContext bootApp(
            int maxEventsPerSession,
            int maxActiveSessions,
            Path tempPath,
            Path storagePath,
            String completedSessionTtl) {
        return new SpringApplicationBuilder(LiveTestApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "--app.wook-live.read-timeout=PT5S",
                "--app.wook-live.max-events-per-session=" + maxEventsPerSession,
                "--app.wook-live.max-active-sessions=" + maxActiveSessions,
                "--app.wook-live.temp-dir=" + tempPath.toAbsolutePath(),
                "--app.wook-live.storage-dir=" + storagePath.toAbsolutePath(),
                "--app.wook-live.completed-session-ttl=" + completedSessionTtl,
                "--app.wook-live.cleanup-interval=PT1H",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--jwt.expiration-ms=300000");
    }

    @AfterAll
    void stopEnvironment() throws IOException {
        if (app != null) {
            app.close();
        }
        if (pythonServer != null) {
            pythonServer.stop(0);
        }
        deleteTreeQuietly(tempDir);
        deleteTreeQuietly(storageDir);
    }

    @BeforeEach
    void resetFixtures() throws IOException {
        pythonRequests.clear();
        layoutStore.clear();
        seatsByZone.clear();
        seatByIdStore.clear();
        vehicleStore.clear();
        recordStore.clear();
        vehicleSeatLinks.clear();
        vehicleIdSeq.set(1000);
        recordIdSeq.set(5000);
        txManager.reset();
        cleanupDirectory(tempDir);
        cleanupDirectory(storageDir);

        branch1 = BranchEntity.builder().branchId(BRANCH_1_ID).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        branch2 = BranchEntity.builder().branchId(BRANCH_2_ID).branchCode("PG002").name("판교점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();

        FloorEntity floorB1 = FloorEntity.builder().floorId(1L).branch(branch1).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        FloorEntity floorB2 = FloorEntity.builder().floorId(2L).branch(branch2).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();

        zone1 = new ZoneEntity(floorB1, "A", "A구역");
        ReflectionTestUtils.setField(zone1, "zoneId", ZONE_1_ID);
        zone2 = new ZoneEntity(floorB2, "B", "B구역");
        ReflectionTestUtils.setField(zone2, "zoneId", ZONE_2_ID);

        seat101 = new SeatEntity(zone1, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat101, "seatId", 101L);
        seat101.updateOccupancy(OccupancyStatus.EMPTY, null);

        seat102 = new SeatEntity(zone1, "A-02", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat102, "seatId", 102L);
        seat102.updateOccupancy(OccupancyStatus.EMPTY, null);

        seat103Inactive = new SeatEntity(zone1, "A-03", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat103Inactive, "seatId", 103L);
        seat103Inactive.changeActive(false);

        seat201 = new SeatEntity(zone2, "B-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat201, "seatId", 201L);
        seat201.updateOccupancy(OccupancyStatus.EMPTY, null);

        seatsByZone.put(ZONE_1_ID, List.of(seat101, seat102));
        seatsByZone.put(ZONE_2_ID, List.of(seat201));
        seatByIdStore.put(101L, seat101);
        seatByIdStore.put(102L, seat102);
        seatByIdStore.put(103L, seat103Inactive);
        seatByIdStore.put(201L, seat201);

        layoutStore.put(ZONE_1_ID, validZone1Layout());
        layoutStore.put(ZONE_2_ID, WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_2_ID)
                .referenceWidth(1920)
                .referenceHeight(1080)
                .seatsJson("""
                        [
                          {
                            "seat_id": 201,
                            "seat_no": "B-01",
                            "canonical_no": "01",
                            "polygon": [[0.1, 0.2], [0.2, 0.2], [0.2, 0.4], [0.1, 0.4]]
                          }
                        ]
                        """)
                .revision(1L)
                .build());

        admin1A = AdminEntity.builder().adminId(ADMIN_1A_ID).branch(branch1)
                .name("강남관리자A").loginId("admin1a").password("x").build();
        admin1B = AdminEntity.builder().adminId(ADMIN_1B_ID).branch(branch1)
                .name("강남관리자B").loginId("admin1b").password("x").build();
        admin2 = AdminEntity.builder().adminId(ADMIN_2_ID).branch(branch2)
                .name("판교관리자").loginId("admin2").password("x").build();

        wireRepositoryMocks(app);
        pythonHandler = exchange -> exchange.sendResponseHeaders(500, -1);
    }

    @Test
    void runsPlateCompletelyBeforeStartingParkingAndSendsValidatedParkingContext() throws Exception {
        CountDownLatch plateStarted = new CountDownLatch(1);
        CountDownLatch allowPlateComplete = new CountDownLatch(1);
        AtomicInteger parkingCalls = new AtomicInteger(0);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = currentRequestBody.get();
            String sessionId = extractField(body, "session_id");
            startNdjson(exchange);
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                writeLine(exchange, pyEvent(sessionId, 1, "plate", "plate_result", 1200L,
                        "{\"detection_id\":\"det-1\",\"entry_order\":1,\"plate\":\"123가4567\",\"ocr_status\":\"OK\"}"));
                plateStarted.countDown();
                awaitLatch(allowPlateComplete);
                writeLine(exchange, pyEvent(sessionId, 2, "plate", "source_complete", 2000L,
                        "{\"source\":\"plate\",\"processed_until_ms\":2000}"));
            } else if (path.equals(WookLivePythonClient.PARKING_STREAM_PATH)) {
                parkingCalls.incrementAndGet();
                writeLine(exchange, pyEvent(sessionId, 1, "parking", "layout_ready", 0L, validLayoutReadyJson()));
                writeLine(exchange, pyEvent(sessionId, 2, "parking", "vehicle_entered", 5000L,
                        "{\"analysis_vehicle_id\":\"veh-1\",\"initial_track_id\":\"3\",\"entry_order\":1}"));
                writeLine(exchange, pyEvent(sessionId, 3, "parking", "source_complete", 8000L,
                        "{\"source\":\"parking\",\"processed_until_ms\":8000}"));
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        assertThat(plateStarted.await(5, SECONDS)).isTrue();

        // 번호판 분석이 아직 완료되지 않았으므로 주차 분석 요청이 절대 시작되지 않아야 한다.
        Thread.sleep(150);
        assertThat(parkingCalls.get()).isEqualTo(0);
        assertThat(pythonRequests).hasSize(1);
        assertThat(pythonRequests.peek().path()).isEqualTo(WookLivePythonClient.PLATE_STREAM_PATH);

        // 번호판 분석 완료 허용 -> 이후 주차 분석이 시작되어야 한다.
        allowPlateComplete.countDown();
        List<JsonNode> events = readAllEvents(origin, sessionId, 0, admin1AToken);

        assertThat(parkingCalls.get()).isEqualTo(1);
        assertThat(pythonRequests).hasSize(2);
        List<CapturedPythonRequest> reqList = new ArrayList<>(pythonRequests);
        assertThat(reqList.get(0).path()).isEqualTo(WookLivePythonClient.PLATE_STREAM_PATH);
        assertThat(reqList.get(1).path()).isEqualTo(WookLivePythonClient.PARKING_STREAM_PATH);

        // parking_context JSON이 실제 DB 주차면과 등록된 정규화 배치로 정확히 구성되었는지 확인
        JsonNode parkingContext = jsonMapper.readTree(extractField(reqList.get(1).body(), "parking_context"));
        assertThat(parkingContext.path("zone_id").asLong()).isEqualTo(ZONE_1_ID);
        assertThat(parkingContext.path("reference_width").asInt()).isEqualTo(1920);
        assertThat(parkingContext.path("reference_height").asInt()).isEqualTo(1080);
        assertThat(parkingContext.path("seats")).hasSize(2);
        assertThat(parkingContext.path("seats").get(0).path("seat_id").asLong()).isEqualTo(101L);
        assertThat(parkingContext.path("seats").get(0).path("seat_no").asString()).isEqualTo("A-01");
        assertThat(parkingContext.path("seats").get(1).path("seat_id").asLong()).isEqualTo(102L);
        assertThat(parkingContext.path("seats").get(1).path("seat_no").asString()).isEqualTo("A-02");

        // 이벤트 순서 및 event_seq 단조 증가 확인 (Python seq가 parking에서 1로 리셋되어도 event_seq는 연속 증가)
        for (int i = 0; i < events.size(); i++) {
            assertThat(events.get(i).path("event_seq").asLong()).isEqualTo(i + 1L);
            assertThat(events.get(i).has("seq")).isFalse();
        }
        assertThat(events.get(0).path("type").asString()).isEqualTo("session_started");
        JsonNode last = events.get(events.size() - 1);
        assertThat(last.path("type").asString()).isEqualTo("complete");
        assertThat(last.path("data").path("status").asString()).isEqualTo("COMPLETED");

        // 임시 파일이 모두 정리되었고, 운영 DB 쓰기가 발생하지 않았는지 확인
        assertTempDirEmptyEventually(tempDir);
        verify(app.getBean(ParkingRecordRepository.class), never()).saveAndFlush(org.mockito.ArgumentMatchers.any());
        verify(app.getBean(VehicleRepository.class), never()).saveAndFlush(org.mockito.ArgumentMatchers.any());
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
    }

    @Test
    void doesNotStartParkingWhenPlateStreamFails() throws Exception {
        AtomicInteger parkingCalls = new AtomicInteger(0);
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                byte[] err = "{\"detail\":\"plate error\"}".getBytes(UTF_8);
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(500, err.length);
                exchange.getResponseBody().write(err);
            } else {
                parkingCalls.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        List<JsonNode> events = readAllEvents(origin, sessionId, 0, admin1AToken);

        assertThat(parkingCalls.get()).isEqualTo(0);
        assertThat(events).anySatisfy(e -> {
            assertThat(e.path("type").asString()).isEqualTo("error");
            assertThat(e.path("data").path("code").asString()).isEqualTo("UPSTREAM_HTTP_500");
            assertThat(e.path("data").path("fatal").asBoolean()).isTrue();
        });
        JsonNode complete = events.get(events.size() - 1);
        assertThat(complete.path("type").asString()).isEqualTo("complete");
        assertThat(complete.path("data").path("status").asString()).isEqualTo("FAILED");
        assertThat(complete.path("data").path("plate_completed").asBoolean()).isFalse();
        assertThat(complete.path("data").path("parking_completed").asBoolean()).isFalse();
        assertThat(complete.path("data").path("error_code").asString()).isEqualTo("UPSTREAM_HTTP_500");
        assertTempDirEmptyEventually(tempDir);
        assertTempDirEmptyEventually(storageDir);
    }

    @Test
    void consumesFifoQueueWithOcrErrorsDuplicatePlatesQueueEmptyDeduplicationTrackIdChangeAndParkingVideoTime()
            throws Exception {
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                // entry_order 2가 1보다 먼저 도착해도 entry_order 기준으로 FIFO 정렬됨
                writeLine(exchange, pyEvent(sessionId, 1, "plate", "plate_result", 91_000L,
                        "{\"detection_id\":\"det-2\",\"entry_order\":2,\"plate\":\"12가 3456\",\"ocr_status\":\"OK\"}"));
                // 동일 Python (source, seq=1) 중복 이벤트 -> 무시
                writeLine(exchange, pyEvent(sessionId, 1, "plate", "plate_result", 91_000L,
                        "{\"detection_id\":\"det-2\",\"entry_order\":2,\"plate\":\"12가 3456\",\"ocr_status\":\"OK\"}"));
                // 다른 seq이지만 동일 detection_id 중복 -> 무시
                writeLine(exchange, pyEvent(sessionId, 2, "plate", "plate_result", 91_500L,
                        "{\"detection_id\":\"det-2\",\"entry_order\":2,\"plate\":\"12가 3456\",\"ocr_status\":\"OK\"}"));
                // entry_order 1: OCR 실패 (삭제되면 안 되며 1번 차량에 연결되어야 함)
                writeLine(exchange, pyEvent(sessionId, 3, "plate", "plate_result", 80_000L,
                        "{\"detection_id\":\"det-1\",\"entry_order\":1,\"plate\":null,\"ocr_status\":\"OCR_ERROR\"}"));
                // entry_order 3: 동일 번호판 문자열 "12가3456" 재통과 (병합되면 안 됨)
                writeLine(exchange, pyEvent(sessionId, 4, "plate", "plate_result", 95_000L,
                        "{\"detection_id\":\"det-3\",\"entry_order\":3,\"plate\":\"12가3456\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, 5, "plate", "source_complete", 96_000L,
                        "{\"source\":\"plate\",\"processed_until_ms\":96000}"));
            } else {
                writeLine(exchange, pyEvent(sessionId, 1, "parking", "layout_ready", 0L, validLayoutReadyJson()));

                // 최초 tracking_frame만으로는 절대 큐를 소비하지 않아야 한다.
                writeLine(exchange, pyEvent(sessionId, 2, "parking", "tracking_frame", 1000L,
                        """
                        {
                          "frame_index": 20,
                          "pts_ms": 1000,
                          "source_width": 1920,
                          "source_height": 1080,
                          "processed_until_ms": 1000,
                          "tracks": [
                            {
                              "track_id": "3",
                              "analysis_vehicle_id": "veh-1",
                              "bbox": [0.1, 0.2, 0.3, 0.5],
                              "observed": true,
                              "detection_score": 0.91,
                              "parking_status": "NOT_PARKED",
                              "seat_ids": [],
                              "seat_nos": []
                            }
                          ]
                        }
                        """));

                // 차량 1 진입 (주차 영상 시각 2100ms) -> det-1 (OCR_ERROR) 소비
                writeLine(exchange, pyEvent(sessionId, 3, "parking", "vehicle_entered", 2100L,
                        "{\"analysis_vehicle_id\":\"veh-1\",\"initial_track_id\":\"3\",\"entry_order\":1}"));
                // 동일 Python seq=3 중복 -> 무시
                writeLine(exchange, pyEvent(sessionId, 3, "parking", "vehicle_entered", 2100L,
                        "{\"analysis_vehicle_id\":\"veh-1\",\"initial_track_id\":\"3\",\"entry_order\":1}"));
                // 다른 seq=4지만 동일 analysis_vehicle_id 중복 -> 큐 추가 소비 금지
                writeLine(exchange, pyEvent(sessionId, 4, "parking", "vehicle_entered", 2200L,
                        "{\"analysis_vehicle_id\":\"veh-1\",\"initial_track_id\":\"33\",\"entry_order\":1}"));

                // 차량 2 진입 (주차 영상 시각 4500ms) -> det-2 ("12가3456") 소비
                writeLine(exchange, pyEvent(sessionId, 5, "parking", "vehicle_entered", 4500L,
                        "{\"analysis_vehicle_id\":\"veh-2\",\"initial_track_id\":\"7\",\"entry_order\":2}"));

                // 추적 ID가 7 -> 19로 변경되었지만 analysis_vehicle_id="veh-2"가 유지됨 -> 연결 유지, 추가 소비 없음
                writeLine(exchange, pyEvent(sessionId, 6, "parking", "tracking_frame", 5200L,
                        """
                        {
                          "frame_index": 104,
                          "pts_ms": 5200,
                          "source_width": 1920,
                          "source_height": 1080,
                          "processed_until_ms": 5200,
                          "tracks": [
                            {
                              "track_id": "19",
                              "analysis_vehicle_id": "veh-2",
                              "bbox": [0.11, 0.21, 0.21, 0.41],
                              "observed": true,
                              "detection_score": 0.94,
                              "parking_status": "NOT_PARKED",
                              "seat_ids": [],
                              "seat_nos": []
                            }
                          ]
                        }
                        """));
                // Python 주차 상태(WRONG_PARKING)를 Spring이 임의 변경하지 않고 그대로 전달하며, 구버전/중복 버전은 제거
                writeLine(exchange, pyEvent(sessionId, 7, "parking", "parking_changed", 6000L,
                        "{\"analysis_vehicle_id\":\"veh-2\",\"version\":2,\"parking_status\":\"WRONG_PARKING\",\"seat_ids\":[101,102],\"seat_nos\":[\"A-01\",\"A-02\"]}"));
                writeLine(exchange, pyEvent(sessionId, 8, "parking", "parking_changed", 6100L,
                        "{\"analysis_vehicle_id\":\"veh-2\",\"version\":1,\"parking_status\":\"NOT_PARKED\",\"seat_ids\":[],\"seat_nos\":[]}"));

                // 차량 3 진입 (주차 영상 시각 7000ms) -> det-3 ("12가3456" 동일 번호판 재통과) 소비
                writeLine(exchange, pyEvent(sessionId, 9, "parking", "vehicle_entered", 7000L,
                        "{\"analysis_vehicle_id\":\"veh-3\",\"initial_track_id\":\"12\",\"entry_order\":3}"));

                // 차량 4 진입 (주차 영상 시각 9300ms) -> 큐 부족 (QUEUE_EMPTY, plate=null)
                writeLine(exchange, pyEvent(sessionId, 10, "parking", "vehicle_entered", 9300L,
                        "{\"analysis_vehicle_id\":\"veh-4\",\"initial_track_id\":\"15\",\"entry_order\":4}"));

                writeLine(exchange, pyEvent(sessionId, 11, "parking", "source_complete", 10000L,
                        "{\"source\":\"parking\",\"processed_until_ms\":10000}"));
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        List<JsonNode> events = readAllEvents(origin, sessionId, 0, admin1AToken);

        // 최초 tracking_frame(event_seq)은 첫 vehicle_entered와 첫 match_result보다 먼저 나와야 함
        long firstTrackingSeq = events.stream()
                .filter(e -> "tracking_frame".equals(e.path("type").asString()))
                .findFirst().orElseThrow().path("event_seq").asLong();
        long firstMatchSeq = events.stream()
                .filter(e -> "match_result".equals(e.path("type").asString()))
                .findFirst().orElseThrow().path("event_seq").asLong();
        assertThat(firstTrackingSeq).isLessThan(firstMatchSeq);

        // 중복 plate_result는 3개만 전달되어야 함
        long forwardedPlates = events.stream()
                .filter(e -> "plate_result".equals(e.path("type").asString()))
                .count();
        assertThat(forwardedPlates).isEqualTo(3);

        // match_result는 정확히 4건 (veh-1, veh-2, veh-3, veh-4)
        List<JsonNode> matches = events.stream()
                .filter(e -> "match_result".equals(e.path("type").asString()))
                .toList();
        assertThat(matches).hasSize(4);

        // 1) veh-1 -> det-1 OCR_ERROR, video_time_ms는 번호판(80000)이 아니라 주차(2100)
        JsonNode m1 = matches.get(0);
        assertThat(m1.path("source").asString()).isEqualTo("spring");
        assertThat(m1.path("video_time_ms").asLong()).isEqualTo(2100L);
        assertThat(m1.path("data").path("analysis_vehicle_id").asString()).isEqualTo("veh-1");
        assertThat(m1.path("data").path("track_id").asString()).isEqualTo("3");
        assertThat(m1.path("data").path("detection_id").asString()).isEqualTo("det-1");
        assertThat(m1.path("data").path("plate").isNull()).isTrue();
        assertThat(m1.path("data").path("ocr_status").asString()).isEqualTo("OCR_ERROR");
        assertThat(m1.path("data").path("match_status").asString()).isEqualTo("OCR_ERROR");
        assertThat(m1.path("data").path("queue_total").asInt()).isEqualTo(3);
        assertThat(m1.path("data").path("queue_consumed").asInt()).isEqualTo(1);

        // 2) veh-2 -> det-2 "12가3456", video_time_ms는 번호판(91000)이 아니라 주차(4500)
        JsonNode m2 = matches.get(1);
        assertThat(m2.path("video_time_ms").asLong()).isEqualTo(4500L);
        assertThat(m2.path("data").path("analysis_vehicle_id").asString()).isEqualTo("veh-2");
        assertThat(m2.path("data").path("track_id").asString()).isEqualTo("7");
        assertThat(m2.path("data").path("detection_id").asString()).isEqualTo("det-2");
        assertThat(m2.path("data").path("plate").asString()).isEqualTo("12가3456");
        assertThat(m2.path("data").path("ocr_status").asString()).isEqualTo("OK");
        assertThat(m2.path("data").path("match_status").asString()).isEqualTo("MATCHED");
        assertThat(m2.path("data").path("queue_total").asInt()).isEqualTo(3);
        assertThat(m2.path("data").path("queue_consumed").asInt()).isEqualTo(2);

        // 3) veh-3 -> det-3 "12가3456" (동일 번호판 문자열이지만 별도 통과 차량으로 독립 매칭)
        JsonNode m3 = matches.get(2);
        assertThat(m3.path("video_time_ms").asLong()).isEqualTo(7000L);
        assertThat(m3.path("data").path("analysis_vehicle_id").asString()).isEqualTo("veh-3");
        assertThat(m3.path("data").path("detection_id").asString()).isEqualTo("det-3");
        assertThat(m3.path("data").path("plate").asString()).isEqualTo("12가3456");
        assertThat(m3.path("data").path("match_status").asString()).isEqualTo("MATCHED");
        assertThat(m3.path("data").path("queue_total").asInt()).isEqualTo(3);
        assertThat(m3.path("data").path("queue_consumed").asInt()).isEqualTo(3);

        // 4) veh-4 -> QUEUE_EMPTY, plate=null, ocr_status=null, detection_id=null
        JsonNode m4 = matches.get(3);
        assertThat(m4.path("video_time_ms").asLong()).isEqualTo(9300L);
        assertThat(m4.path("data").path("analysis_vehicle_id").asString()).isEqualTo("veh-4");
        assertThat(m4.path("data").path("detection_id").isNull()).isTrue();
        assertThat(m4.path("data").path("plate").isNull()).isTrue();
        assertThat(m4.path("data").path("ocr_status").isNull()).isTrue();
        assertThat(m4.path("data").path("match_status").asString()).isEqualTo("QUEUE_EMPTY");
        assertThat(m4.path("data").path("queue_total").asInt()).isEqualTo(3);
        assertThat(m4.path("data").path("queue_consumed").asInt()).isEqualTo(3);

        // 추적 ID가 7 -> 19로 바뀐 뒤에도 veh-2의 번호판 연결이 유지되는지 확인
        Object binding = ReflectionTestUtils.invokeMethod(
                app.getBean(WookLiveAnalysisService.class), "findVehicleBindingForTest", sessionId, "veh-2");
        assertThat(binding).isNotNull();
        assertThat(ReflectionTestUtils.getField(binding, "plate")).isEqualTo("12가3456");
        assertThat(ReflectionTestUtils.getField(binding, "detectionId")).isEqualTo("det-2");
        assertThat(ReflectionTestUtils.getField(binding, "matchStatus")).isEqualTo("MATCHED");
        assertThat(ReflectionTestUtils.getField(binding, "latestTrackId")).isEqualTo("19");

        // parking_changed는 version 2만 1건 전달되고 Python의 WRONG_PARKING 상태가 보존됨
        List<JsonNode> parkingChanges = events.stream()
                .filter(e -> "parking_changed".equals(e.path("type").asString()))
                .toList();
        assertThat(parkingChanges).hasSize(1);
        assertThat(parkingChanges.get(0).path("data").path("parking_status").asString()).isEqualTo("WRONG_PARKING");
        assertThat(parkingChanges.get(0).path("data").path("seat_ids")).hasSize(2);

        // after_seq로 중간부터 재구독 시 누락/중복 없이 이어받는지 확인
        long midSeq = m2.path("event_seq").asLong();
        List<JsonNode> resumed = readAllEvents(origin, sessionId, midSeq, admin1AToken);
        assertThat(resumed).isNotEmpty();
        assertThat(resumed.get(0).path("event_seq").asLong()).isEqualTo(midSeq + 1);
        assertThat(resumed.get(resumed.size() - 1).path("event_seq").asLong())
                .isEqualTo(events.get(events.size() - 1).path("event_seq").asLong());
    }

    @Test
    void streamsNdjsonLineByLineInRealTimeBeforeUpstreamCompletes() throws Exception {
        CountDownLatch allowNextFrame = new CountDownLatch(1);
        CountDownLatch allowParkingEnd = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                writeLine(exchange, pyEvent(sessionId, 1, "plate", "plate_result", 500L,
                        "{\"detection_id\":\"det-1\",\"entry_order\":1,\"plate\":\"77마7777\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, 2, "plate", "source_complete", 1000L,
                        "{\"source\":\"plate\",\"processed_until_ms\":1000}"));
            } else {
                writeLine(exchange, pyEvent(sessionId, 1, "parking", "vehicle_entered", 1500L,
                        "{\"analysis_vehicle_id\":\"veh-rt\",\"initial_track_id\":\"1\",\"entry_order\":1}"));
                // 스트림을 열어둔 채 첫 match_result가 React에 즉시 도달할 때까지 대기
                awaitLatch(allowNextFrame);
                writeLine(exchange, pyEvent(sessionId, 2, "parking", "tracking_frame", 2000L,
                        "{\"frame_index\":40,\"pts_ms\":2000,\"source_width\":1920,\"source_height\":1080,\"processed_until_ms\":2000,\"tracks\":[]}"));
                awaitLatch(allowParkingEnd);
                writeLine(exchange, pyEvent(sessionId, 3, "parking", "source_complete", 2500L,
                        "{\"source\":\"parking\",\"processed_until_ms\":2500}"));
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);

        HttpResponse<InputStream> streamRes = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sessionId + "/events?after_seq=0"))
                        .timeout(Duration.ofSeconds(10))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertThat(streamRes.statusCode()).isEqualTo(200);
        assertThat(streamRes.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains(MediaType.APPLICATION_NDJSON_VALUE);

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(streamRes.body(), UTF_8))) {
            // Python parking 스트림이 아직 끝나기 전에 match_result까지 실시간으로 수신해야 한다.
            boolean sawMatchBeforeEnd = false;
            String line;
            while ((line = reader.readLine()) != null) {
                JsonNode ev = jsonMapper.readTree(line);
                if ("match_result".equals(ev.path("type").asString())) {
                    assertThat(ev.path("data").path("plate").asString()).isEqualTo("77마7777");
                    sawMatchBeforeEnd = true;
                    allowNextFrame.countDown();
                    break;
                }
            }
            assertThat(sawMatchBeforeEnd).isTrue();

            // 다음 tracking_frame도 source_complete 전에 실시간으로 수신해야 한다.
            boolean sawTrackingBeforeEnd = false;
            while ((line = reader.readLine()) != null) {
                JsonNode ev = jsonMapper.readTree(line);
                if ("tracking_frame".equals(ev.path("type").asString())) {
                    sawTrackingBeforeEnd = true;
                    allowParkingEnd.countDown();
                    break;
                }
            }
            assertThat(sawTrackingBeforeEnd).isTrue();

            boolean sawComplete = false;
            while ((line = reader.readLine()) != null) {
                JsonNode ev = jsonMapper.readTree(line);
                if ("complete".equals(ev.path("type").asString())) {
                    assertThat(ev.path("data").path("status").asString()).isEqualTo("COMPLETED");
                    sawComplete = true;
                    break;
                }
            }
            assertThat(sawComplete).isTrue();
        }
    }

    @Test
    void distinguishesGetDisconnectFromExplicitCancelAndAbortsPythonAndDeletesTempFilesOnCancel() throws Exception {
        CountDownLatch plateOpen = new CountDownLatch(1);
        CountDownLatch allowLateWrite = new CountDownLatch(1);
        CountDownLatch pythonAborted = new CountDownLatch(1);
        AtomicInteger parkingCalls = new AtomicInteger(0);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractField(currentRequestBody.get(), "session_id");
            if (path.equals(WookLivePythonClient.PARKING_STREAM_PATH)) {
                parkingCalls.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            startNdjson(exchange);
            writeLine(exchange, pyEvent(sessionId, 1, "plate", "plate_result", 400L,
                    "{\"detection_id\":\"det-1\",\"entry_order\":1,\"plate\":\"55바5555\",\"ocr_status\":\"OK\"}"));
            plateOpen.countDown();
            awaitLatch(allowLateWrite);
            try {
                writeLine(exchange, pyEvent(sessionId, 2, "plate", "plate_result", 900L,
                        "{\"detection_id\":\"det-2\",\"entry_order\":2,\"plate\":\"99하9999\",\"ocr_status\":\"OK\"}"));
                byte[] flood = new byte[65536];
                for (int i = 0; i < 64; i++) {
                    exchange.getResponseBody().write(flood);
                    exchange.getResponseBody().flush();
                }
            } catch (IOException aborted) {
                pythonAborted.countDown();
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        assertThat(plateOpen.await(5, SECONDS)).isTrue();

        // 1) 이벤트 GET 연결을 열었다가 먼저 끊어도 백그라운드 분석이 취소되지 않아야 한다.
        HttpResponse<InputStream> earlySubscriber = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sessionId + "/events?after_seq=0"))
                        .timeout(Duration.ofSeconds(10))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertThat(earlySubscriber.statusCode()).isEqualTo(200);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(earlySubscriber.body(), UTF_8))) {
            JsonNode first = jsonMapper.readTree(reader.readLine());
            assertThat(first.path("type").asString()).isEqualTo("session_started");
        }
        Thread.sleep(100);
        // 여전히 실행 중이므로 임시 파일이 존재해야 한다.
        assertThat(countFiles(tempDir)).isGreaterThan(0);

        // 2) 다른 관리자·다른 지점은 취소할 수 없다 (403).
        assertThat(postCancel(origin, sessionId, admin1BToken).statusCode()).isEqualTo(403);
        assertThat(postCancel(origin, sessionId, admin2Token).statusCode()).isEqualTo(403);

        // 3) 명시적 취소 호출 -> 200 CANCELED + Python HTTP 스트림 실제 중단 + 임시 파일 정리
        HttpResponse<String> cancelRes = postCancel(origin, sessionId, admin1AToken);
        assertThat(cancelRes.statusCode()).isEqualTo(200);
        JsonNode cancelJson = jsonMapper.readTree(cancelRes.body());
        assertThat(cancelJson.path("session_id").asString()).isEqualTo(sessionId);
        assertThat(cancelJson.path("status").asString()).isEqualTo("CANCELED");

        // 멱등 재취소
        assertThat(postCancel(origin, sessionId, admin1AToken).statusCode()).isEqualTo(200);

        allowLateWrite.countDown();
        assertThat(pythonAborted.await(5, SECONDS)).isTrue();
        assertThat(parkingCalls.get()).isEqualTo(0);

        // 이벤트 이력에 CANCELED complete가 기록되었고, 취소 후 늦게 온 det-2는 차단되었는지 확인
        List<JsonNode> events = readAllEvents(origin, sessionId, 0, admin1AToken);
        assertThat(events.get(events.size() - 1).path("type").asString()).isEqualTo("complete");
        assertThat(events.get(events.size() - 1).path("data").path("status").asString()).isEqualTo("CANCELED");
        assertThat(events).noneMatch(e -> "det-2".equals(e.path("data").path("detection_id").asString()));

        assertTempDirEmptyEventually(tempDir);
        assertTempDirEmptyEventually(storageDir);
    }

    @Test
    void cancelsDuringParkingPhaseAbortsParkingStreamAndCleansUpTempFiles() throws Exception {
        CountDownLatch parkingOpen = new CountDownLatch(1);
        CountDownLatch allowLateParkingWrite = new CountDownLatch(1);
        CountDownLatch parkingAborted = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sessionId = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                writeLine(exchange, pyEvent(sessionId, 1, "plate", "plate_result", 500L,
                        "{\"detection_id\":\"det-1\",\"entry_order\":1,\"plate\":\"44라4444\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sessionId, 2, "plate", "source_complete", 1000L,
                        "{\"source\":\"plate\",\"processed_until_ms\":1000}"));
            } else {
                writeLine(exchange, pyEvent(sessionId, 1, "parking", "layout_ready", 0L, validLayoutReadyJson()));
                parkingOpen.countDown();
                awaitLatch(allowLateParkingWrite);
                try {
                    writeLine(exchange, pyEvent(sessionId, 2, "parking", "vehicle_entered", 3000L,
                            "{\"analysis_vehicle_id\":\"veh-late\",\"initial_track_id\":\"1\",\"entry_order\":1}"));
                    byte[] flood = new byte[65536];
                    for (int i = 0; i < 64; i++) {
                        exchange.getResponseBody().write(flood);
                        exchange.getResponseBody().flush();
                    }
                } catch (IOException aborted) {
                    parkingAborted.countDown();
                }
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        assertThat(parkingOpen.await(5, SECONDS)).isTrue();

        HttpResponse<String> cancelRes = postCancel(origin, sessionId, admin1AToken);
        assertThat(cancelRes.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(cancelRes.body()).path("status").asString()).isEqualTo("CANCELED");

        allowLateParkingWrite.countDown();
        assertThat(parkingAborted.await(5, SECONDS)).isTrue();

        List<JsonNode> events = readAllEvents(origin, sessionId, 0, admin1AToken);
        assertThat(events.get(events.size() - 1).path("data").path("status").asString()).isEqualTo("CANCELED");
        assertThat(events).noneMatch(e -> "veh-late".equals(e.path("data").path("analysis_vehicle_id").asString()));
        assertTempDirEmptyEventually(tempDir);
        assertTempDirEmptyEventually(storageDir);
    }

    @Test
    void enforcesAuthPermissionsSessionIsolationAndRegisteredLayoutValidation() throws Exception {
        // 1) 미인증 401, 회원 403
        assertThat(postCreateSession(origin, ZONE_1_ID, null).statusCode()).isEqualTo(401);
        assertThat(postCreateSession(origin, ZONE_1_ID, memberToken).statusCode()).isEqualTo(403);

        // 2) 다른 지점 구역 접근 차단 (403)
        assertThat(postCreateSession(origin, ZONE_1_ID, admin2Token).statusCode()).isEqualTo(403);

        // 3) 등록 배치 없음 -> 422 LAYOUT_NOT_REGISTERED (임의 좌표 생성 금지)
        layoutStore.remove(ZONE_1_ID);
        HttpResponse<String> noLayout = postCreateSession(origin, ZONE_1_ID, admin1AToken);
        assertThat(noLayout.statusCode()).isEqualTo(422);
        assertThat(jsonMapper.readTree(noLayout.body()).path("code").asString()).isEqualTo("LAYOUT_NOT_REGISTERED");

        // 4) 등록 배치와 현재 DB 주차면 불일치 (주차면 개수 부족) -> 422 LAYOUT_MISMATCH
        layoutStore.put(ZONE_1_ID, WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_1_ID)
                .referenceWidth(1920)
                .referenceHeight(1080)
                .seatsJson("""
                        [
                          {
                            "seat_id": 101,
                            "seat_no": "A-01",
                            "polygon": [[0.1, 0.2], [0.2, 0.2], [0.2, 0.4], [0.1, 0.4]]
                          }
                        ]
                        """)
                .revision(1L)
                .build());
        HttpResponse<String> mismatchLayout = postCreateSession(origin, ZONE_1_ID, admin1AToken);
        assertThat(mismatchLayout.statusCode()).isEqualTo(422);
        assertThat(jsonMapper.readTree(mismatchLayout.body()).path("code").asString()).isEqualTo("LAYOUT_MISMATCH");

        // 5) 0~1 정규화 범위를 벗어난 픽셀 좌표 -> 422 LAYOUT_MISMATCH
        layoutStore.put(ZONE_1_ID, WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_1_ID)
                .referenceWidth(1920)
                .referenceHeight(1080)
                .seatsJson("""
                        [
                          {
                            "seat_id": 101,
                            "seat_no": "A-01",
                            "polygon": [[100, 200], [200, 200], [200, 400], [100, 400]]
                          },
                          {
                            "seat_id": 102,
                            "seat_no": "A-02",
                            "polygon": [[0.3, 0.2], [0.4, 0.2], [0.4, 0.4], [0.3, 0.4]]
                          }
                        ]
                        """)
                .revision(1L)
                .build());
        HttpResponse<String> invalidCoords = postCreateSession(origin, ZONE_1_ID, admin1AToken);
        assertThat(invalidCoords.statusCode()).isEqualTo(422);
        assertThat(jsonMapper.readTree(invalidCoords.body()).path("code").asString()).isEqualTo("LAYOUT_MISMATCH");

        // 정상 배치 복구 후 세션 생성 -> 다른 관리자/지점의 구독·취소 차단 + 없는 세션 404 확인
        layoutStore.put(ZONE_1_ID, validZone1Layout());
        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sid = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            String src = path.equals(WookLivePythonClient.PLATE_STREAM_PATH) ? "plate" : "parking";
            writeLine(exchange, pyEvent(sid, 1, src, "source_complete", 100L,
                    "{\"source\":\"" + src + "\",\"processed_until_ms\":100}"));
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        readAllEvents(origin, sessionId, 0, admin1AToken);

        assertThat(getEventsRaw(origin, sessionId, 0, null).statusCode()).isEqualTo(401);
        assertThat(getEventsRaw(origin, sessionId, 0, memberToken).statusCode()).isEqualTo(403);
        assertThat(getEventsRaw(origin, sessionId, 0, admin1BToken).statusCode()).isEqualTo(403);
        assertThat(getEventsRaw(origin, sessionId, 0, admin2Token).statusCode()).isEqualTo(403);
        assertThat(getEventsRaw(origin, "non-existent-session", 0, admin1AToken).statusCode()).isEqualTo(404);
        assertThat(postCancel(origin, "non-existent-session", admin1AToken).statusCode()).isEqualTo(404);

        // 기존 V2 latest 조회는 실시간 분석 세션에 전혀 영향받지 않고 204를 유지해야 한다.
        HttpResponse<String> v2Latest = http.send(
                HttpRequest.newBuilder(URI.create(origin + "/api/admin/wook-analysis/v2/sessions/latest?branchId=1"))
                        .timeout(Duration.ofSeconds(5))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
        assertThat(v2Latest.statusCode()).isEqualTo(204);
        assertTempDirEmptyEventually(tempDir);
    }

    @Test
    void failsSessionExplicitlyOnEventBufferOverflowAndEnforcesConcurrencyLimit() throws Exception {
        Path limitedTempDir = Files.createTempDirectory(tempDir, "limited-");
        try (ConfigurableApplicationContext limitedApp = bootApp(4, 1, limitedTempDir)) {
            wireRepositoryMocks(limitedApp);
            String limitedOrigin = "http://127.0.0.1:"
                    + limitedApp.getEnvironment().getRequiredProperty("local.server.port");

            // 1) 이벤트 한도(4건) 초과 시 조용히 누락하지 않고 EVENT_LIMIT_EXCEEDED 오류로 종료
            pythonHandler = exchange -> {
                String path = exchange.getRequestURI().getPath();
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                    writeLine(exchange, pyEvent(sid, 1, "plate", "plate_result", 100L,
                            "{\"detection_id\":\"d1\",\"entry_order\":1,\"plate\":\"11가1111\",\"ocr_status\":\"OK\"}"));
                    writeLine(exchange, pyEvent(sid, 2, "plate", "plate_result", 200L,
                            "{\"detection_id\":\"d2\",\"entry_order\":2,\"plate\":\"22나2222\",\"ocr_status\":\"OK\"}"));
                    writeLine(exchange, pyEvent(sid, 3, "plate", "plate_result", 300L,
                            "{\"detection_id\":\"d3\",\"entry_order\":3,\"plate\":\"33다3333\",\"ocr_status\":\"OK\"}"));
                    // session_started(1) + d1(2) + d2(3) + d3(4) => 다음 이벤트에서 한도 4 초과!
                    try {
                        writeLine(exchange, pyEvent(sid, 4, "plate", "source_complete", 400L,
                                "{\"source\":\"plate\",\"processed_until_ms\":400}"));
                    } catch (IOException ignored) {
                    }
                }
            };

            HttpResponse<String> accepted = postCreateSession(limitedOrigin, ZONE_1_ID, admin1AToken);
            assertThat(accepted.statusCode()).isEqualTo(202);
            String overflowSessionId = jsonMapper.readTree(accepted.body()).path("session_id").asString();

            List<JsonNode> events = readAllEvents(limitedOrigin, overflowSessionId, 0, admin1AToken);
            assertThat(events).anySatisfy(e -> {
                assertThat(e.path("type").asString()).isEqualTo("error");
                assertThat(e.path("data").path("code").asString()).isEqualTo("EVENT_LIMIT_EXCEEDED");
                assertThat(e.path("data").path("fatal").asBoolean()).isTrue();
            });
            assertThat(events.get(events.size() - 1).path("type").asString()).isEqualTo("complete");
            assertThat(events.get(events.size() - 1).path("data").path("status").asString()).isEqualTo("FAILED");
            assertTempDirEmptyEventually(limitedTempDir);

            // 2) 동시 작업 수 한도(1) 초과 시 429 반환
            CountDownLatch holding = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            pythonHandler = exchange -> {
                String path = exchange.getRequestURI().getPath();
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                holding.countDown();
                awaitLatch(release);
                try {
                    String src = path.equals(WookLivePythonClient.PLATE_STREAM_PATH) ? "plate" : "parking";
                    writeLine(exchange, pyEvent(sid, 1, src, "source_complete", 100L,
                            "{\"source\":\"" + src + "\",\"processed_until_ms\":100}"));
                } catch (IOException ignored) {
                }
            };

            HttpResponse<String> first = postCreateSession(limitedOrigin, ZONE_1_ID, admin1AToken);
            assertThat(first.statusCode()).isEqualTo(202);
            String firstId = jsonMapper.readTree(first.body()).path("session_id").asString();
            assertThat(holding.await(5, SECONDS)).isTrue();

            HttpResponse<String> second = postCreateSession(limitedOrigin, ZONE_1_ID, admin1AToken);
            assertThat(second.statusCode()).isEqualTo(429);
            assertThat(jsonMapper.readTree(second.body()).path("code").asString())
                    .isEqualTo("CONCURRENCY_LIMIT_EXCEEDED");

            assertThat(postCancel(limitedOrigin, firstId, admin1AToken).statusCode()).isEqualTo(200);
            release.countDown();
            assertTempDirEmptyEventually(limitedTempDir);
        }
    }

    @Test
    void continuesAnalysisAfterEventsDisconnectRestoresLatestAndServesRangeMediaAndOrderedTimeline() throws Exception {
        byte[] parkingBytes = new byte[4096];
        for (int i = 0; i < parkingBytes.length; i++) {
            parkingBytes[i] = (byte) ((i * 17 + 3) & 0xFF);
        }
        CountDownLatch plateSent = new CountDownLatch(1);
        CountDownLatch allowProceed = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sid = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                writeLine(exchange, pyEvent(sid, 1, "plate", "plate_result", 80_000L,
                        "{\"detection_id\":\"det-r1\",\"entry_order\":1,\"plate\":\"12가3456\",\"ocr_status\":\"OK\","
                                + "\"confidence\":{\"plate_detection\":0.88,\"ocr_vote_agreement\":0.75}}"));
                plateSent.countDown();
                awaitLatch(allowProceed);
                writeLine(exchange, pyEvent(sid, 2, "plate", "source_complete", 81_000L,
                        "{\"source\":\"plate\",\"processed_until_ms\":81000}"));
            } else {
                writeLine(exchange, pyEvent(sid, 1, "parking", "layout_ready", 0L, validLayoutReadyJson()));
                // pts_ms 3000이 1000보다 먼저 도착해도 timeline은 pts_ms 순으로 정렬되며, 과거 프레임 상태는 유지된다.
                writeLine(exchange, pyEvent(sid, 2, "parking", "tracking_frame", 3000L,
                        """
                        {
                          "frame_index": 60,
                          "pts_ms": 3000,
                          "source_width": 1920,
                          "source_height": 1080,
                          "processed_until_ms": 3000,
                          "tracks": [
                            {
                              "track_id": "9",
                              "analysis_vehicle_id": "veh-r1",
                              "bbox": [0.1, 0.2, 0.2, 0.4],
                              "observed": true,
                              "detection_score": 0.92,
                              "parking_status": "NOT_PARKED",
                              "seat_ids": [],
                              "seat_nos": []
                            }
                          ]
                        }
                        """));
                writeLine(exchange, pyEvent(sid, 3, "parking", "tracking_frame", 1000L,
                        """
                        {
                          "frame_index": 20,
                          "pts_ms": 1000,
                          "source_width": 1920,
                          "source_height": 1080,
                          "processed_until_ms": 1000,
                          "tracks": [
                            {
                              "track_id": "3",
                              "analysis_vehicle_id": "veh-r1",
                              "bbox": [0.05, 0.1, 0.15, 0.3],
                              "observed": true,
                              "detection_score": 0.90,
                              "parking_status": "NOT_PARKED",
                              "seat_ids": [],
                              "seat_nos": []
                            }
                          ]
                        }
                        """));
                writeLine(exchange, pyEvent(sid, 4, "parking", "vehicle_entered", 1200L,
                        "{\"analysis_vehicle_id\":\"veh-r1\",\"initial_track_id\":\"3\",\"entry_order\":1,"
                                + "\"confidence\":{\"vehicle_detection\":0.91}}"));
                writeLine(exchange, pyEvent(sid, 5, "parking", "parking_changed", 5000L,
                        "{\"analysis_vehicle_id\":\"veh-r1\",\"version\":1,\"parking_status\":\"PARKED\","
                                + "\"seat_ids\":[101],\"seat_nos\":[\"A-01\"],"
                                + "\"confidence\":{\"vehicle_detection\":0.95}}"));
                writeLine(exchange, pyEvent(sid, 6, "parking", "source_complete", 8000L,
                        "{\"source\":\"parking\",\"processed_until_ms\":8000}"));
            }
        };

        // 1) 세션 시작(원본 주차 영상 바이트 지정)
        HttpResponse<String> createRes = postCreateSessionWithBytes(
                origin, ZONE_1_ID, admin1AToken, "FAKE_PLATE".getBytes(UTF_8), parkingBytes);
        assertThat(createRes.statusCode()).isEqualTo(202);
        String sessionId = jsonMapper.readTree(createRes.body()).path("session_id").asString();
        assertThat(plateSent.await(5, SECONDS)).isTrue();

        // 2) 브라우저 이벤트 GET 연결을 열었다가 끊어도 분석은 계속 진행되어야 한다.
        HttpResponse<InputStream> streamRes = http.send(
                HttpRequest.newBuilder(URI.create(origin + BASE + "/sessions/" + sessionId + "/events?after_seq=0"))
                        .timeout(Duration.ofSeconds(10))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertThat(streamRes.statusCode()).isEqualTo(200);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(streamRes.body(), UTF_8))) {
            assertThat(jsonMapper.readTree(reader.readLine()).path("type").asString()).isEqualTo("session_started");
        }

        // 완료 전 media/timeline 조회는 409
        assertThat(getRawBytes(origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1AToken, null).statusCode())
                .isEqualTo(409);
        assertThat(getJson(origin, BASE + "/sessions/" + sessionId + "/timeline", admin1AToken).statusCode())
                .isEqualTo(409);

        // 분석 완료 허용
        allowProceed.countDown();
        JsonNode status = waitUntilStatus(origin, sessionId, admin1AToken, "COMPLETED");

        // 3) status / latest 복원 응답에 전체 frames가 없으며, 재생 URL과 차량 결과가 정확히 복원된다.
        assertThat(status.has("frames")).isFalse();
        assertThat(status.path("branch_id").asLong()).isEqualTo(BRANCH_1_ID);
        assertThat(status.path("floor_id").asLong()).isEqualTo(1L);
        assertThat(status.path("zone_id").asLong()).isEqualTo(ZONE_1_ID);
        assertThat(status.path("duration_ms").asLong()).isEqualTo(8000L);
        assertThat(status.path("processed_frames").asInt()).isEqualTo(2);
        assertThat(status.path("media_url").asString()).isEqualTo(BASE + "/sessions/" + sessionId + "/media/parking");
        assertThat(status.path("timeline_url").asString()).isEqualTo(BASE + "/sessions/" + sessionId + "/timeline");
        assertThat(status.path("result_rows")).hasSize(1);

        JsonNode row = status.path("result_rows").get(0);
        assertThat(row.path("analysis_vehicle_id").asString()).isEqualTo("veh-r1");
        assertThat(row.path("plate_number").asString()).isEqualTo("12가3456");
        assertThat(row.path("parking_status").asString()).isEqualTo("PARKED");
        assertThat(row.path("seat_ids").get(0).asLong()).isEqualTo(101L);
        assertThat(row.path("confidence").path("vehicle_detection").asDouble()).isEqualTo(0.95);
        assertThat(row.path("confidence").path("plate_detection").asDouble()).isEqualTo(0.88);
        assertThat(row.path("confidence").path("ocr_vote_agreement").asDouble()).isEqualTo(0.75);
        assertThat(row.path("version").asInt()).isEqualTo(1);
        assertThat(row.path("saveable").asBoolean()).isTrue();
        assertThat(row.path("saved").asBoolean()).isFalse();

        // latest 권한 및 격리 검증
        HttpResponse<String> latestOwner = getJson(origin, BASE + "/sessions/latest?branchId=1", admin1AToken);
        assertThat(latestOwner.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(latestOwner.body()).path("session_id").asString()).isEqualTo(sessionId);
        assertThat(getJson(origin, BASE + "/sessions/latest?branchId=1", admin1BToken).statusCode()).isEqualTo(204);
        assertThat(getJson(origin, BASE + "/sessions/latest?branchId=2", admin1AToken).statusCode()).isEqualTo(403);
        assertThat(getJson(origin, BASE + "/sessions/latest?branchId=1", admin2Token).statusCode()).isEqualTo(403);
        assertThat(getJson(origin, BASE + "/sessions/" + sessionId, admin1BToken).statusCode()).isEqualTo(403);
        assertThat(getRawBytes(origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1BToken, null).statusCode())
                .isEqualTo(403);
        assertThat(getJson(origin, BASE + "/sessions/" + sessionId + "/timeline", admin2Token).statusCode())
                .isEqualTo(403);

        // 번호판 입력 임시 파일은 삭제되었고, 재생용 주차 미디어와 timeline 파일은 storageDir에 유지된다.
        assertTempDirEmptyEventually(tempDir);
        assertThat(countFiles(storageDir)).isEqualTo(2);

        // 4) 원본 주차 영상 Range / 206 / HEAD / 416 검증
        HttpResponse<byte[]> fullMedia = getRawBytes(
                origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1AToken, null);
        assertThat(fullMedia.statusCode()).isEqualTo(200);
        assertThat(fullMedia.headers().firstValue(HttpHeaders.ACCEPT_RANGES).orElse("")).isEqualTo("bytes");
        assertThat(fullMedia.body()).isEqualTo(parkingBytes);

        HttpResponse<byte[]> headMedia = headRawBytes(
                origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1AToken, null);
        assertThat(headMedia.statusCode()).isEqualTo(200);
        assertThat(headMedia.headers().firstValue(HttpHeaders.CONTENT_LENGTH).orElse(""))
                .isEqualTo(String.valueOf(parkingBytes.length));
        assertThat(headMedia.body()).isEmpty();

        HttpResponse<byte[]> rangeMid = getRawBytes(
                origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1AToken, "bytes=512-1023");
        assertThat(rangeMid.statusCode()).isEqualTo(206);
        assertThat(rangeMid.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes 512-1023/" + parkingBytes.length);
        assertThat(rangeMid.body()).isEqualTo(Arrays.copyOfRange(parkingBytes, 512, 1024));

        HttpResponse<byte[]> rangeSuffix = getRawBytes(
                origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1AToken, "bytes=-64");
        assertThat(rangeSuffix.statusCode()).isEqualTo(206);
        assertThat(rangeSuffix.body()).isEqualTo(
                Arrays.copyOfRange(parkingBytes, parkingBytes.length - 64, parkingBytes.length));

        HttpResponse<byte[]> badRange = getRawBytes(
                origin, BASE + "/sessions/" + sessionId + "/media/parking", admin1AToken, "bytes=99999-");
        assertThat(badRange.statusCode()).isEqualTo(416);
        assertThat(badRange.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes */" + parkingBytes.length);

        // 5) timeline 검증: frames가 pts_ms 오름차순(1000 -> 3000)이며 과거 프레임 상태가 PARKED로 덮어쓰이지 않음
        HttpResponse<String> timelineRes = getJson(origin, BASE + "/sessions/" + sessionId + "/timeline", admin1AToken);
        assertThat(timelineRes.statusCode()).isEqualTo(200);
        JsonNode timeline = jsonMapper.readTree(timelineRes.body());
        assertThat(timeline.path("session_id").asString()).isEqualTo(sessionId);
        assertThat(timeline.path("duration_ms").asLong()).isEqualTo(8000L);
        assertThat(timeline.path("layout").path("seats")).hasSize(2);
        assertThat(timeline.path("frames")).hasSize(2);
        assertThat(timeline.path("frames").get(0).path("pts_ms").asLong()).isEqualTo(1000L);
        assertThat(timeline.path("frames").get(1).path("pts_ms").asLong()).isEqualTo(3000L);
        assertThat(timeline.path("frames").get(0).path("tracks").get(0).path("parking_status").asString())
                .isEqualTo("NOT_PARKED");
        assertThat(timeline.path("frames").get(1).path("tracks").get(0).path("parking_status").asString())
                .isEqualTo("NOT_PARKED");

        assertThat(timeline.path("events")).hasSize(2);
        assertThat(timeline.path("events").get(0).path("type").asString()).isEqualTo("match_result");
        assertThat(timeline.path("events").get(0).path("video_time_ms").asLong()).isEqualTo(1200L);
        assertThat(timeline.path("events").get(1).path("type").asString()).isEqualTo("parking_changed");
        assertThat(timeline.path("events").get(1).path("video_time_ms").asLong()).isEqualTo(5000L);
    }

    @Test
    void savesDirectlyWithIdempotencyVersionConflictDomainGuardsAndTransactionRollbackSafety() throws Exception {
        // 비활성 주차면(103)을 구역 목록에 포함시키고 등록 배치에도 일치시킨다.
        seatsByZone.put(ZONE_1_ID, List.of(seat101, seat102, seat103Inactive));
        layoutStore.put(ZONE_1_ID, WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_1_ID)
                .referenceWidth(1920)
                .referenceHeight(1080)
                .seatsJson("""
                        [
                          {"seat_id":101,"seat_no":"A-01","canonical_no":"01","polygon":[[0.1,0.2],[0.2,0.2],[0.2,0.4],[0.1,0.4]]},
                          {"seat_id":102,"seat_no":"A-02","canonical_no":"02","polygon":[[0.3,0.2],[0.4,0.2],[0.4,0.4],[0.3,0.4]]},
                          {"seat_id":103,"seat_no":"A-03","canonical_no":"03","polygon":[[0.5,0.2],[0.6,0.2],[0.6,0.4],[0.5,0.4]]}
                        ]
                        """)
                .revision(1L)
                .build());

        pythonHandler = exchange -> {
            String path = exchange.getRequestURI().getPath();
            String sid = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            if (path.equals(WookLivePythonClient.PLATE_STREAM_PATH)) {
                writeLine(exchange, pyEvent(sid, 1, "plate", "plate_result", 1000L,
                        "{\"detection_id\":\"d1\",\"entry_order\":1,\"plate\":\"12가3456\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sid, 2, "plate", "plate_result", 2000L,
                        "{\"detection_id\":\"d2\",\"entry_order\":2,\"plate\":\"34나5678\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sid, 3, "plate", "plate_result", 3000L,
                        "{\"detection_id\":\"d3\",\"entry_order\":3,\"plate\":\"56다7890\",\"ocr_status\":\"OK\"}"));
                writeLine(exchange, pyEvent(sid, 4, "plate", "plate_result", 4000L,
                        "{\"detection_id\":\"d4\",\"entry_order\":4,\"plate\":null,\"ocr_status\":\"OCR_ERROR\"}"));
                writeLine(exchange, pyEvent(sid, 5, "plate", "source_complete", 5000L,
                        "{\"source\":\"plate\",\"processed_until_ms\":5000}"));
            } else {
                writeLine(exchange, pyEvent(sid, 1, "parking", "vehicle_entered", 1000L,
                        "{\"analysis_vehicle_id\":\"v-ok\",\"initial_track_id\":\"1\",\"entry_order\":1}"));
                writeLine(exchange, pyEvent(sid, 2, "parking", "parking_changed", 2000L,
                        "{\"analysis_vehicle_id\":\"v-ok\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[101],\"seat_nos\":[\"A-01\"]}"));

                writeLine(exchange, pyEvent(sid, 3, "parking", "vehicle_entered", 2500L,
                        "{\"analysis_vehicle_id\":\"v-not-parked\",\"initial_track_id\":\"2\",\"entry_order\":2}"));
                writeLine(exchange, pyEvent(sid, 4, "parking", "parking_changed", 3000L,
                        "{\"analysis_vehicle_id\":\"v-not-parked\",\"version\":1,\"parking_status\":\"NOT_PARKED\",\"seat_ids\":[],\"seat_nos\":[]}"));

                writeLine(exchange, pyEvent(sid, 5, "parking", "vehicle_entered", 3500L,
                        "{\"analysis_vehicle_id\":\"v-wrong\",\"initial_track_id\":\"3\",\"entry_order\":3}"));
                writeLine(exchange, pyEvent(sid, 6, "parking", "parking_changed", 4000L,
                        "{\"analysis_vehicle_id\":\"v-wrong\",\"version\":1,\"parking_status\":\"WRONG_PARKING\",\"seat_ids\":[101,102],\"seat_nos\":[\"A-01\",\"A-02\"]}"));

                writeLine(exchange, pyEvent(sid, 7, "parking", "vehicle_entered", 4500L,
                        "{\"analysis_vehicle_id\":\"v-ocr\",\"initial_track_id\":\"4\",\"entry_order\":4}"));
                writeLine(exchange, pyEvent(sid, 8, "parking", "parking_changed", 5000L,
                        "{\"analysis_vehicle_id\":\"v-ocr\",\"version\":1,\"parking_status\":\"PARKED\",\"seat_ids\":[102],\"seat_nos\":[\"A-02\"]}"));

                writeLine(exchange, pyEvent(sid, 9, "parking", "source_complete", 6000L,
                        "{\"source\":\"parking\",\"processed_until_ms\":6000}"));
            }
        };

        String sessionId = createSessionAndGetId(ZONE_1_ID, admin1AToken);
        JsonNode completed = waitUntilStatus(origin, sessionId, admin1AToken, "COMPLETED");
        assertThat(completed.path("result_rows")).hasSize(4);

        // 미주차·다중 오주차는 saveable=false이며 저장 시도 시 422 거부
        assertThat(completed.path("result_rows").get(1).path("saveable").asBoolean()).isFalse();
        assertThat(completed.path("result_rows").get(2).path("saveable").asBoolean()).isFalse();
        assertThat(postSaveVehicle(origin, sessionId, "v-not-parked", admin1AToken,
                UUID.randomUUID().toString(), 1, "34나5678", 101L, "2026-12-25T14:30:00").statusCode())
                .isEqualTo(422);
        assertThat(postSaveVehicle(origin, sessionId, "v-wrong", admin1AToken,
                UUID.randomUUID().toString(), 1, "56다7890", 101L, "2026-12-25T14:30:00").statusCode())
                .isEqualTo(422);

        // 1) 정상 단일 주차 차량 v-ok 직접 저장(사용자 번호판 보정 "99하 9999" -> "99하9999", 실제 entry_time)
        String reqId1 = UUID.randomUUID().toString();
        HttpResponse<String> save1 = postSaveVehicle(origin, sessionId, "v-ok", admin1AToken,
                reqId1, 1, "99하 9999", 101L, "2026-12-25T14:30:00");
        assertThat(save1.statusCode()).isEqualTo(200);
        JsonNode save1Json = jsonMapper.readTree(save1.body());
        assertThat(save1Json.path("version").asInt()).isEqualTo(2);
        long savedRecordId = save1Json.path("record").path("recordId").asLong();
        assertThat(savedRecordId).isGreaterThan(0);
        assertThat(save1Json.path("record").path("plateNumber").asString()).isEqualTo("99하9999");
        assertThat(save1Json.path("record").path("seatId").asLong()).isEqualTo(101L);
        assertThat(save1Json.path("record").path("status").asString()).isEqualTo("PARKED");
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicleSeatLinks.values()).contains(101L);
        verify(app.getBean(NotificationService.class), times(1))
                .signalBranchAdmins(BRANCH_1_ID, NotificationService.PARKING_CHANGED);

        // 2) 동일 request_id + 동일 내용 재요청 -> 멱등 200 (중복 기록 생성 안 됨)
        HttpResponse<String> replay = postSaveVehicle(origin, sessionId, "v-ok", admin1AToken,
                reqId1, 1, "99하 9999", 101L, "2026-12-25T14:30:00");
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(replay.body()).path("record").path("recordId").asLong())
                .isEqualTo(savedRecordId);
        assertThat(recordStore).hasSize(1);

        // 3) 동일 request_id + 다른 내용 -> 409 REQUEST_ID_CONFLICT
        HttpResponse<String> conflictReqId = postSaveVehicle(origin, sessionId, "v-ok", admin1AToken,
                reqId1, 1, "88거8888", 101L, "2026-12-25T14:30:00");
        assertThat(conflictReqId.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(conflictReqId.body()).path("code").asString()).isEqualTo("REQUEST_ID_CONFLICT");

        // 4) 새 request_id + 구버전(1) -> 409 STALE_VEHICLE_VERSION, 최신버전(2) -> 409 VEHICLE_ALREADY_SAVED
        HttpResponse<String> staleVer = postSaveVehicle(origin, sessionId, "v-ok", admin1AToken,
                UUID.randomUUID().toString(), 1, "99하9999", 101L, "2026-12-25T14:30:00");
        assertThat(staleVer.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(staleVer.body()).path("code").asString()).isEqualTo("STALE_VEHICLE_VERSION");

        HttpResponse<String> dupVehicle = postSaveVehicle(origin, sessionId, "v-ok", admin1AToken,
                UUID.randomUUID().toString(), 2, "99하9999", 101L, "2026-12-25T14:30:00");
        assertThat(dupVehicle.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(dupVehicle.body()).path("code").asString()).isEqualTo("VEHICLE_ALREADY_SAVED");

        // 5) latest/status 복원 시 저장 상태가 유지되며, 원본 AI 번호판("12가3456")과 타임라인은 변경되지 않는다.
        JsonNode restored = jsonMapper.readTree(getJson(origin, BASE + "/sessions/latest?branchId=1", admin1AToken).body());
        JsonNode restoredOk = restored.path("result_rows").get(0);
        assertThat(restoredOk.path("plate_number").asString()).isEqualTo("12가3456");
        assertThat(restoredOk.path("saved").asBoolean()).isTrue();
        assertThat(restoredOk.path("version").asInt()).isEqualTo(2);
        assertThat(restoredOk.path("saved_plate_number").asString()).isEqualTo("99하9999");
        assertThat(restoredOk.path("record").path("recordId").asLong()).isEqualTo(savedRecordId);
        JsonNode timeline = jsonMapper.readTree(
                getJson(origin, BASE + "/sessions/" + sessionId + "/timeline", admin1AToken).body());
        assertThat(timeline.path("events").get(0).path("data").path("plate").asString()).isEqualTo("12가3456");

        // 6) 점유 면(101), 미출차 차량("99하9999"), 현재 주차면 연결 차량("66사6666"), 다른 구역 면(201), 비활성 면(103), 잘못된 번호판 거부
        VehicleEntity alreadySeatedVehicle = new VehicleEntity("66사6666", null,
                com.example.chagok.vehicle.model.entity.VehicleType.NORMAL);
        ReflectionTestUtils.setField(alreadySeatedVehicle, "vehicleId", vehicleIdSeq.incrementAndGet());
        ReflectionTestUtils.setField(alreadySeatedVehicle, "seat", seat201);
        vehicleStore.put(alreadySeatedVehicle.getVehicleId(), alreadySeatedVehicle);

        assertThat(postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                UUID.randomUUID().toString(), 1, "77마7777", 101L, "2026-12-25T14:35:00").statusCode())
                .isEqualTo(409);
        assertThat(postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                UUID.randomUUID().toString(), 1, "99하9999", 102L, "2026-12-25T14:35:00").statusCode())
                .isEqualTo(409);
        assertThat(postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                UUID.randomUUID().toString(), 1, "66사6666", 102L, "2026-12-25T14:35:00").statusCode())
                .isEqualTo(409);
        assertThat(postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                UUID.randomUUID().toString(), 1, "77마7777", 201L, "2026-12-25T14:35:00").statusCode())
                .isEqualTo(422);
        assertThat(postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                UUID.randomUUID().toString(), 1, "77마7777", 103L, "2026-12-25T14:35:00").statusCode())
                .isEqualTo(422);
        assertThat(postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                UUID.randomUUID().toString(), 1, "   ", 102L, "2026-12-25T14:35:00").statusCode())
                .isEqualTo(400);

        // 7) DB 트랜잭션 커밋 실패 시 부분 저장/메모리 오염 방지 -> 복구 후 동일 요청 재시도 성공
        String reqIdRollback = UUID.randomUUID().toString();
        txManager.failAllCommits();
        HttpResponse<String> failedCommit = postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                reqIdRollback, 1, "77마7777", 102L, "2026-12-25T14:35:00");
        assertThat(failedCommit.statusCode()).isGreaterThanOrEqualTo(500);

        JsonNode afterRollback = jsonMapper.readTree(
                getJson(origin, BASE + "/sessions/" + sessionId, admin1AToken).body());
        JsonNode ocrRowAfterFail = afterRollback.path("result_rows").get(3);
        assertThat(ocrRowAfterFail.path("saved").asBoolean()).isFalse();
        assertThat(ocrRowAfterFail.path("version").asInt()).isEqualTo(1);

        // 롤백 시뮬레이션 정리 후 재시도 성공
        txManager.reset();
        recordStore.entrySet().removeIf(e -> "77마7777".equals(e.getValue().getVehicle().getPlateNumber()));
        seat102.updateOccupancy(OccupancyStatus.EMPTY, null);
        HttpResponse<String> retrySuccess = postSaveVehicle(origin, sessionId, "v-ocr", admin1AToken,
                reqIdRollback, 1, "77마7777", 102L, "2026-12-25T14:35:00");
        assertThat(retrySuccess.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(retrySuccess.body()).path("version").asInt()).isEqualTo(2);
    }

    @Test
    void retainsCompletedMediaAndTimelineUntilTtlExpiryThenCleansUp() throws Exception {
        Path ttlTemp = Files.createTempDirectory(tempDir, "ttl-temp-");
        Path ttlStorage = Files.createTempDirectory(storageDir, "ttl-storage-");
        try (ConfigurableApplicationContext ttlApp = bootApp(20_000, 2, ttlTemp, ttlStorage, "PT0.15S")) {
            wireRepositoryMocks(ttlApp);
            String ttlOrigin = "http://127.0.0.1:" + ttlApp.getEnvironment().getRequiredProperty("local.server.port");

            pythonHandler = exchange -> {
                String path = exchange.getRequestURI().getPath();
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                String src = path.equals(WookLivePythonClient.PLATE_STREAM_PATH) ? "plate" : "parking";
                writeLine(exchange, pyEvent(sid, 1, src, "source_complete", 500L,
                        "{\"source\":\"" + src + "\",\"processed_until_ms\":500}"));
            };

            HttpResponse<String> created = postCreateSession(ttlOrigin, ZONE_1_ID, admin1AToken);
            assertThat(created.statusCode()).isEqualTo(202);
            String sid = jsonMapper.readTree(created.body()).path("session_id").asString();
            waitUntilStatus(ttlOrigin, sid, admin1AToken, "COMPLETED");

            // 완료 직후 보관 기간 내에는 원본 영상과 타임라인이 모두 유지·조회된다.
            assertThat(countFiles(ttlStorage)).isEqualTo(2);
            assertThat(getJson(ttlOrigin, BASE + "/sessions/latest?branchId=1", admin1AToken).statusCode())
                    .isEqualTo(200);

            // 보관 기간 만료 후 정리 실행 시 미디어·타임라인·세션이 회수된다.
            Thread.sleep(250);
            ReflectionTestUtils.invokeMethod(ttlApp.getBean(WookLiveAnalysisService.class), "cleanupExpiredSessions");
            assertTempDirEmptyEventually(ttlStorage);
            assertThat(getJson(ttlOrigin, BASE + "/sessions/latest?branchId=1", admin1AToken).statusCode())
                    .isEqualTo(204);
            assertThat(getJson(ttlOrigin, BASE + "/sessions/" + sid, admin1AToken).statusCode()).isEqualTo(404);
        }
    }

    private void wireRepositoryMocks(ConfigurableApplicationContext ctx) {
        AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
        ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
        SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
        WookZoneLayoutV2Repository layoutRepo = ctx.getBean(WookZoneLayoutV2Repository.class);
        BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
        ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);
        VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
        WookParkingOnlyRepository parkingOnlyRepo = ctx.getBean(WookParkingOnlyRepository.class);
        NotificationService notificationService = ctx.getBean(NotificationService.class);

        reset(adminRepo, zoneRepo, seatRepo, layoutRepo, branchRepo, recordRepo, vehicleRepo,
                parkingOnlyRepo, notificationService);

        when(adminRepo.findById(ADMIN_1A_ID)).thenReturn(Optional.of(admin1A));
        when(adminRepo.findById(ADMIN_1B_ID)).thenReturn(Optional.of(admin1B));
        when(adminRepo.findById(ADMIN_2_ID)).thenReturn(Optional.of(admin2));
        when(branchRepo.findById(BRANCH_1_ID)).thenReturn(Optional.of(branch1));
        when(branchRepo.findById(BRANCH_2_ID)).thenReturn(Optional.of(branch2));
        when(zoneRepo.findById(ZONE_1_ID)).thenReturn(Optional.of(zone1));
        when(zoneRepo.findById(ZONE_2_ID)).thenReturn(Optional.of(zone2));
        when(seatRepo.findAllByZone_ZoneId(anyLong()))
                .thenAnswer(inv -> seatsByZone.getOrDefault(inv.getArgument(0, Long.class), List.of()));
        when(seatRepo.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(seatByIdStore.get(inv.getArgument(0, Long.class))));
        when(seatRepo.findByIdForUpdate(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(seatByIdStore.get(inv.getArgument(0, Long.class))));
        when(seatRepo.saveAndFlush(any(SeatEntity.class))).thenAnswer(inv -> {
            SeatEntity s = inv.getArgument(0);
            seatByIdStore.put(s.getSeatId(), s);
            return s;
        });

        when(vehicleRepo.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(vehicleStore.get(inv.getArgument(0, Long.class))));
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
                ReflectionTestUtils.setField(v, "vehicleId", vehicleIdSeq.incrementAndGet());
            }
            vehicleStore.put(v.getVehicleId(), v);
            return v;
        });

        when(recordRepo.saveAndFlush(any(ParkingRecordEntity.class))).thenAnswer(inv -> {
            ParkingRecordEntity r = inv.getArgument(0);
            if (r.getRecordId() == null) {
                ReflectionTestUtils.setField(r, "recordId", recordIdSeq.incrementAndGet());
            }
            recordStore.put(r.getRecordId(), r);
            return r;
        });

        when(parkingOnlyRepo.findOpenRecordSeatIdsByZoneId(anyLong())).thenAnswer(inv -> {
            Long zId = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getExitTime() == null
                            && r.getSeat() != null
                            && r.getSeat().getZone().getZoneId().equals(zId))
                    .map(r -> r.getSeat().getSeatId())
                    .distinct()
                    .toList();
        });
        when(parkingOnlyRepo.existsOpenRecordByVehicleId(anyLong())).thenAnswer(inv -> {
            Long vId = inv.getArgument(0);
            return recordStore.values().stream()
                    .anyMatch(r -> r.getExitTime() == null && r.getVehicle().getVehicleId().equals(vId));
        });
        when(parkingOnlyRepo.existsOpenRecordBySeatId(anyLong())).thenAnswer(inv -> {
            Long sId = inv.getArgument(0);
            return recordStore.values().stream()
                    .anyMatch(r -> r.getExitTime() == null
                            && r.getSeat() != null
                            && r.getSeat().getSeatId().equals(sId));
        });
        when(parkingOnlyRepo.updateVehicleSeat(anyLong(), any(SeatEntity.class), any(LocalDateTime.class)))
                .thenAnswer(inv -> {
                    Long vId = inv.getArgument(0);
                    SeatEntity seat = inv.getArgument(1);
                    vehicleSeatLinks.put(vId, seat.getSeatId());
                    return 1;
                });

        when(layoutRepo.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(layoutStore.get(inv.getArgument(0, Long.class))));
    }

    private WookZoneLayoutV2Entity validZone1Layout() {
        return WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_1_ID)
                .referenceWidth(1920)
                .referenceHeight(1080)
                .seatsJson("""
                        [
                          {
                            "seat_id": 101,
                            "seat_no": "A-01",
                            "canonical_no": "01",
                            "polygon": [[0.1, 0.2], [0.2, 0.2], [0.2, 0.4], [0.1, 0.4]]
                          },
                          {
                            "seat_id": 102,
                            "seat_no": "A-02",
                            "canonical_no": "02",
                            "polygon": [[0.3, 0.2], [0.4, 0.2], [0.4, 0.4], [0.3, 0.4]]
                          }
                        ]
                        """)
                .revision(1L)
                .build();
    }

    private static String validLayoutReadyJson() {
        return """
                {
                  "source_width": 1920,
                  "source_height": 1080,
                  "seats": [
                    {
                      "seat_id": 101,
                      "seat_no": "A-01",
                      "polygon": [[0.1, 0.2], [0.2, 0.2], [0.2, 0.4], [0.1, 0.4]]
                    },
                    {
                      "seat_id": 102,
                      "seat_no": "A-02",
                      "polygon": [[0.3, 0.2], [0.4, 0.2], [0.4, 0.4], [0.3, 0.4]]
                    }
                  ]
                }
                """;
    }

    private String createSessionAndGetId(long zoneId, String token) throws Exception {
        HttpResponse<String> response = postCreateSession(origin, zoneId, token);
        assertThat(response.statusCode()).isEqualTo(202);
        JsonNode json = jsonMapper.readTree(response.body());
        assertThat(json.path("status").asString()).isEqualTo("ACCEPTED");
        assertThat(json.path("session_id").asString()).isNotBlank();
        return json.path("session_id").asString();
    }

    private HttpResponse<String> postCreateSession(String baseOrigin, long zoneId, String token) throws Exception {
        StringBuilder sb = new StringBuilder();
        appendFilePart(sb, "plateVideo", "plate.mp4", "FAKE_PLATE_VIDEO");
        appendFilePart(sb, "parkingVideo", "parking.mp4", "FAKE_PARKING_VIDEO");
        appendFieldPart(sb, "zoneId", String.valueOf(zoneId));
        sb.append("--").append(BOUNDARY).append("--\r\n");

        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseOrigin + BASE + "/sessions"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofString(sb.toString(), UTF_8));
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> postCreateSessionWithBytes(
            String baseOrigin, long zoneId, String token, byte[] plateBytes, byte[] parkingBytes) throws Exception {
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        baos.write(("--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"plateVideo\"; filename=\"plate.mp4\"\r\n"
                + "Content-Type: video/mp4\r\n\r\n").getBytes(UTF_8));
        baos.write(plateBytes);
        baos.write("\r\n".getBytes(UTF_8));
        baos.write(("--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"parkingVideo\"; filename=\"parking.mp4\"\r\n"
                + "Content-Type: video/mp4\r\n\r\n").getBytes(UTF_8));
        baos.write(parkingBytes);
        baos.write("\r\n".getBytes(UTF_8));
        baos.write(("--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"zoneId\"\r\n\r\n"
                + zoneId + "\r\n"
                + "--" + BOUNDARY + "--\r\n").getBytes(UTF_8));

        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseOrigin + BASE + "/sessions"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()));
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> getJson(String baseOrigin, String path, String token) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseOrigin + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<byte[]> getRawBytes(
            String baseOrigin, String path, String token, String rangeHeader) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseOrigin + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (rangeHeader != null) {
            req.header(HttpHeaders.RANGE, rangeHeader);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> headRawBytes(
            String baseOrigin, String path, String token, String rangeHeader) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseOrigin + path))
                .timeout(Duration.ofSeconds(10))
                .method("HEAD", HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (rangeHeader != null) {
            req.header(HttpHeaders.RANGE, rangeHeader);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> postSaveVehicle(
            String baseOrigin,
            String sessionId,
            String analysisVehicleId,
            String token,
            String requestId,
            int expectedVersion,
            String plateNumber,
            Long seatId,
            String entryTimeIso) throws Exception {
        String payload = "{"
                + "\"request_id\":\"" + requestId + "\","
                + "\"expected_version\":" + expectedVersion + ","
                + "\"plate_number\":\"" + plateNumber + "\","
                + "\"seat_id\":" + seatId + ","
                + "\"entry_time\":\"" + entryTimeIso + "\""
                + "}";
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(baseOrigin + BASE + "/sessions/" + sessionId
                                + "/vehicles/" + analysisVehicleId + "/save"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(payload, UTF_8));
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private JsonNode waitUntilStatus(
            String baseOrigin, String sessionId, String token, String expectedStatus) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> res = getJson(baseOrigin, BASE + "/sessions/" + sessionId, token);
            assertThat(res.statusCode()).isEqualTo(200);
            last = jsonMapper.readTree(res.body());
            if (expectedStatus.equals(last.path("status").asString())) {
                return last;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Expected status=" + expectedStatus + " but last was " + last);
    }

    private HttpResponse<String> postCancel(String baseOrigin, String sessionId, String token) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(baseOrigin + BASE + "/sessions/" + sessionId + "/cancel"))
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> getEventsRaw(
            String baseOrigin, String sessionId, long afterSeq, String token) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(baseOrigin + BASE + "/sessions/" + sessionId + "/events?after_seq=" + afterSeq))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private List<JsonNode> readAllEvents(
            String baseOrigin, String sessionId, long afterSeq, String token) throws Exception {
        HttpResponse<String> response = getEventsRaw(baseOrigin, sessionId, afterSeq, token);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains(MediaType.APPLICATION_NDJSON_VALUE);

        List<JsonNode> events = new ArrayList<>();
        for (String line : response.body().split("\\R")) {
            if (!line.isBlank()) {
                events.add(jsonMapper.readTree(line));
            }
        }
        return events;
    }

    private static void appendFieldPart(StringBuilder sb, String name, String value) {
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                .append(value).append("\r\n");
    }

    private static void appendFilePart(StringBuilder sb, String name, String filename, String content) {
        sb.append("--").append(BOUNDARY).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name)
                .append("\"; filename=\"").append(filename).append("\"\r\n")
                .append("Content-Type: video/mp4\r\n\r\n")
                .append(content).append("\r\n");
    }

    private static void startNdjson(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_NDJSON_VALUE);
        exchange.sendResponseHeaders(200, 0);
    }

    private static void writeLine(HttpExchange exchange, String line) throws IOException {
        exchange.getResponseBody().write((line + "\n").getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    private static String pyEvent(
            String sessionId, long seq, String source, String type, Long videoTimeMs, String dataJson) {
        String timeJson = videoTimeMs == null ? "null" : String.valueOf(videoTimeMs);
        return "{\"session_id\":\"" + sessionId
                + "\",\"seq\":" + seq
                + ",\"source\":\"" + source
                + "\",\"type\":\"" + type
                + "\",\"video_time_ms\":" + timeJson
                + ",\"data\":" + dataJson.replace("\r", "").replace("\n", "")
                + "}";
    }

    private static String extractField(String body, String name) {
        Pattern p = Pattern.compile(
                "name=\"" + Pattern.quote(name) + "\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n(.*?)\\r\\n--",
                Pattern.DOTALL);
        Matcher m = p.matcher(body);
        assertThat(m.find()).as("multipart field '%s' should exist", name).isTrue();
        return m.group(1).trim();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static long countFiles(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (var stream = Files.list(dir)) {
            return stream.filter(Files::isRegularFile).count();
        }
    }

    private static void assertTempDirEmptyEventually(Path dir) throws Exception {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            if (countFiles(dir) == 0) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(countFiles(dir)).as("temporary uploaded video files should be cleaned up").isEqualTo(0);
    }

    private static void cleanupDirectory(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                if (Files.isRegularFile(p)) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void deleteTreeQuietly(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        }
    }

    private record CapturedPythonRequest(String method, String path, String contentType, String body) {
    }

    static class ControllableTxManager extends AbstractPlatformTransactionManager {
        private final AtomicBoolean failCommits = new AtomicBoolean(false);

        void reset() {
            failCommits.set(false);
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
                throw new TransactionSystemException("Simulated DB commit failure");
            }
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
        }
    }

    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import({
            WookLiveAnalysisController.class,
            WookLiveAnalysisService.class,
            WookLivePythonClient.class,
            WookLiveZoneContextService.class,
            WookLiveAnalysisStorageService.class,
            WookLiveAnalysisSaveService.class,
            WookControllerV2.class,
            WookServiceV2.class,
            WookPersistenceV2Service.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class LiveTestApplication {
        @Bean
        ControllableTxManager transactionManager() {
            return new ControllableTxManager();
        }

        @Bean
        AdminRepository adminRepository() {
            return mock(AdminRepository.class);
        }

        @Bean
        BranchRepository branchRepository() {
            return mock(BranchRepository.class);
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
        VehicleRepository vehicleRepository() {
            return mock(VehicleRepository.class);
        }

        @Bean
        ParkingRecordRepository parkingRecordRepository() {
            return mock(ParkingRecordRepository.class);
        }

        @Bean
        WookParkingOnlyRepository wookParkingOnlyRepository() {
            return mock(WookParkingOnlyRepository.class);
        }

        @Bean
        NotificationService notificationService() {
            return mock(NotificationService.class);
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
