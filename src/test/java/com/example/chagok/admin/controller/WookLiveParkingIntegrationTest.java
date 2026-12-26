package com.example.chagok.admin.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.util.Arrays;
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
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookAnalysisResultV2Repository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookLiveParkingPythonClient;
import com.example.chagok.admin.service.WookLiveParkingService;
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
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class WookLiveParkingIntegrationTest {

    private static final String BASE = WookLiveParkingService.BASE_PATH;
    private static final String BOUNDARY = "wook-live-parking-boundary";
    private static final long BRANCH_1_ID = 1L;
    private static final long BRANCH_2_ID = 2L;
    private static final long ZONE_1_ID = 10L;
    private static final long ZONE_2_ID = 20L;
    private static final long ADMIN_1A_ID = 100L;
    private static final long ADMIN_1B_ID = 101L;
    private static final long ADMIN_2_ID = 200L;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final Queue<CapturedPythonRequest> pythonRequests = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<String> currentRequestBody = new ThreadLocal<>();

    private Path tempRoot;
    private Path inputTempDir;
    private Path resultDir;
    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private ConfigurableApplicationContext app;
    private String origin;
    private String admin1AToken;
    private String admin1BToken;
    private String admin2Token;
    private String memberToken;

    private final Map<Long, WookZoneLayoutV2Entity> layoutStore = new ConcurrentHashMap<>();
    private final Map<Long, List<SeatEntity>> seatsByZone = new ConcurrentHashMap<>();

    private BranchEntity branch1;
    private BranchEntity branch2;
    private ZoneEntity zone1;
    private ZoneEntity zone2;
    private SeatEntity seat101;
    private SeatEntity seat102;
    private SeatEntity seat201;
    private AdminEntity admin1A;
    private AdminEntity admin1B;
    private AdminEntity admin2;

    @BeforeAll
    void startEnvironment() throws IOException {
        tempRoot = Files.createTempDirectory("wook-live-parking-it-");
        inputTempDir = Files.createDirectories(tempRoot.resolve("input"));
        resultDir = Files.createDirectories(tempRoot.resolve("results"));

        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/wook-live-parking/v1/", exchange -> {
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

        app = bootApp(4, 2, "PT30M", inputTempDir, resultDir);
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");

        JwtProvider jwt = app.getBean(JwtProvider.class);
        admin1AToken = jwt.createToken(ADMIN_1A_ID, LoginUser.ROLE_ADMIN);
        admin1BToken = jwt.createToken(ADMIN_1B_ID, LoginUser.ROLE_ADMIN);
        admin2Token = jwt.createToken(ADMIN_2_ID, LoginUser.ROLE_ADMIN);
        memberToken = jwt.createToken(999L, LoginUser.ROLE_MEMBER);
    }

    private ConfigurableApplicationContext bootApp(
            int maxActiveSessions,
            int workerThreads,
            String resultRetention,
            Path inputDir,
            Path resDir) {
        return new SpringApplicationBuilder(LiveParkingTestApplication.class).run(
                "--server.port=0",
                "--spring.config.location=optional:classpath:/vehicle-match-test.properties",
                "--spring.autoconfigure.exclude=" + DataSourceAutoConfiguration.class.getName(),
                "--app.plate-api.base-url=http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "--app.wook-live-parking.read-timeout=PT5S",
                "--app.wook-live-parking.delete-timeout=PT2S",
                "--app.wook-live-parking.max-active-sessions=" + maxActiveSessions,
                "--app.wook-live-parking.worker-threads=" + workerThreads,
                "--app.wook-live-parking.result-retention=" + resultRetention,
                "--app.wook-live-parking.cleanup-interval=PT1H",
                "--app.wook-live-parking.input-temp-dir=" + inputDir.toAbsolutePath(),
                "--app.wook-live-parking.result-dir=" + resDir.toAbsolutePath(),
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
        deleteTreeQuietly(tempRoot);
    }

    @BeforeEach
    void resetFixtures() throws IOException {
        pythonRequests.clear();
        layoutStore.clear();
        seatsByZone.clear();
        cleanupDirectory(inputTempDir);
        cleanupDirectory(resultDir);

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

        seat201 = new SeatEntity(zone2, "B-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat201, "seatId", 201L);
        seat201.updateOccupancy(OccupancyStatus.EMPTY, null);

        seatsByZone.put(ZONE_1_ID, List.of(seat101, seat102));
        seatsByZone.put(ZONE_2_ID, List.of(seat201));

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
    void processesProgressStaysEncodingDuringVideoDownloadTransitionsToReadyAndSupportsRange206And416()
            throws Exception {
        byte[] sampleMp4 = createSampleMp4Bytes(4096);
        String resultId = "res-live-001";
        CountDownLatch plateProgressSent = new CountDownLatch(1);
        CountDownLatch allowParkingAndReady = new CountDownLatch(1);
        CountDownLatch downloadStarted = new CountDownLatch(1);
        CountDownLatch allowDownloadFinish = new CountDownLatch(1);
        CountDownLatch pythonDeleteReceived = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                String sessionId = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sessionId, 1, "progress",
                        "{\"stage\":\"PLATE\",\"processed_frames\":120,\"total_frames\":600}"));
                // 동일 seq=1 중복은 무시되어야 한다.
                writeLine(exchange, pyEvent(sessionId, 1, "progress",
                        "{\"stage\":\"PLATE\",\"processed_frames\":999,\"total_frames\":600}"));
                plateProgressSent.countDown();
                awaitLatch(allowParkingAndReady);

                writeLine(exchange, pyEvent(sessionId, 2, "progress",
                        "{\"stage\":\"PARKING\",\"processed_frames\":300,\"total_frames\":600}"));
                writeLine(exchange, pyEvent(sessionId, 3, "progress",
                        "{\"stage\":\"ENCODING\",\"processed_frames\":600,\"total_frames\":600}"));
                writeLine(exchange, pyEvent(sessionId, 4, "ready",
                        "{\"result_id\":\"" + resultId
                                + "\",\"width\":1920,\"height\":1080,\"duration_ms\":16000,\"mime_type\":\"video/mp4\"}"));
            } else if ("GET".equals(method) && path.equals("/wook-live-parking/v1/results/" + resultId + "/video")) {
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "video/mp4");
                exchange.sendResponseHeaders(200, sampleMp4.length);
                OutputStream out = exchange.getResponseBody();
                out.write(sampleMp4, 0, 512);
                out.flush();
                downloadStarted.countDown();
                awaitLatch(allowDownloadFinish);
                out.write(sampleMp4, 512, sampleMp4.length - 512);
                out.flush();
            } else if ("DELETE".equals(method) && path.equals("/wook-live-parking/v1/results/" + resultId)) {
                pythonDeleteReceived.countDown();
                exchange.sendResponseHeaders(204, -1);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
        };

        // 1) 세션 생성 -> 202 QUEUED
        HttpResponse<String> createRes = postCreateSession(origin, ZONE_1_ID, admin1AToken, "../../evil.mp4");
        assertThat(createRes.statusCode()).isEqualTo(202);
        JsonNode created = jsonMapper.readTree(createRes.body());
        String sessionId = created.path("session_id").asString();
        assertThat(sessionId).isNotBlank();
        assertThat(created.path("status").asString()).isEqualTo("QUEUED");

        // 2) PLATE 진행 상태 반영 검증
        assertThat(plateProgressSent.await(5, SECONDS)).isTrue();
        JsonNode midStatus = waitUntilStatusOrStage(origin, sessionId, admin1AToken, "ANALYZING", "PLATE");
        assertThat(midStatus.path("processed_frames").asInt()).isEqualTo(120);
        assertThat(midStatus.path("total_frames").asInt()).isEqualTo(600);
        assertThat(midStatus.path("video_url").isNull()).isTrue();
        assertThat(midStatus.path("error").isNull()).isTrue();

        // 분석 중 /video 조회는 409
        assertThat(getVideoRaw(origin, sessionId, admin1AToken, null).statusCode()).isEqualTo(409);

        // 3) ready 이벤트 후 MP4 다운로드 중에는 절대 READY로 표시되면 안 됨!
        allowParkingAndReady.countDown();
        assertThat(downloadStarted.await(5, SECONDS)).isTrue();
        JsonNode downloadingStatus = jsonMapper.readTree(
                getStatus(origin, sessionId, admin1AToken).body());
        assertThat(downloadingStatus.path("status").asString()).isEqualTo("ENCODING");
        assertThat(downloadingStatus.path("video_url").isNull()).isTrue();
        assertThat(getVideoRaw(origin, sessionId, admin1AToken, null).statusCode()).isEqualTo(409);

        // 4) 다운로드 완료 허용 -> READY 전환 + Python DELETE 호출 + 입력 임시 파일 정리 + 결과 MP4 유지
        allowDownloadFinish.countDown();
        JsonNode readyStatus = waitUntilTerminal(origin, sessionId, admin1AToken);
        assertThat(readyStatus.path("status").asString()).isEqualTo("READY");
        assertThat(readyStatus.path("stage").isNull()).isTrue();
        assertThat(readyStatus.path("video_url").asString()).isEqualTo(BASE + "/sessions/" + sessionId + "/video");
        assertThat(readyStatus.path("error").isNull()).isTrue();

        assertThat(pythonDeleteReceived.await(5, SECONDS)).isTrue();

        // Python으로 전송된 parking_context 검증
        CapturedPythonRequest analyzeReq = pythonRequests.stream()
                .filter(r -> r.path().equals(WookLiveParkingPythonClient.ANALYZE_PATH))
                .findFirst().orElseThrow();
        JsonNode parkingContext = jsonMapper.readTree(extractField(analyzeReq.body(), "parking_context"));
        assertThat(parkingContext.path("zone_id").asLong()).isEqualTo(ZONE_1_ID);
        assertThat(parkingContext.path("reference_width").asInt()).isEqualTo(1920);
        assertThat(parkingContext.path("reference_height").asInt()).isEqualTo(1080);
        assertThat(parkingContext.path("seats")).hasSize(2);
        assertThat(parkingContext.path("seats").get(0).path("seat_id").asLong()).isEqualTo(101L);

        // 입력 임시 파일은 즉시 삭제되었지만, 결과 MP4는 사용자 파일명 없이 안전 경로로 남아 있어야 한다.
        assertDirEmptyEventually(inputTempDir);
        assertThat(countRegularFiles(resultDir)).isEqualTo(1);
        assertThat(Files.exists(resultDir.resolve(sessionId + ".mp4"))).isTrue();
        assertThat(Files.exists(resultDir.resolve(sessionId + ".mp4.part"))).isFalse();

        // 5) 분석 완료 후 전체 영상 200 재생 + HEAD 검증
        HttpResponse<byte[]> fullVideo = getVideoBytes(origin, sessionId, admin1AToken, null);
        assertThat(fullVideo.statusCode()).isEqualTo(200);
        assertThat(fullVideo.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse("")).isEqualTo("video/mp4");
        assertThat(fullVideo.headers().firstValue(HttpHeaders.ACCEPT_RANGES).orElse("")).isEqualTo("bytes");
        assertThat(fullVideo.headers().firstValue(HttpHeaders.CONTENT_DISPOSITION).orElse("")).isEqualTo("inline");
        assertThat(fullVideo.body()).isEqualTo(sampleMp4);

        HttpResponse<byte[]> headVideo = headVideo(origin, sessionId, admin1AToken, null);
        assertThat(headVideo.statusCode()).isEqualTo(200);
        assertThat(headVideo.headers().firstValue(HttpHeaders.CONTENT_LENGTH).orElse(""))
                .isEqualTo(String.valueOf(sampleMp4.length));
        assertThat(headVideo.body()).isEmpty();

        // 6) HTTP Range / 206 탐색(앞부분, 중간, 열린 끝, suffix tail, 범위 클램핑) 검증
        HttpResponse<byte[]> rangeFirst = getVideoBytes(origin, sessionId, admin1AToken, "bytes=0-127");
        assertThat(rangeFirst.statusCode()).isEqualTo(206);
        assertThat(rangeFirst.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes 0-127/" + sampleMp4.length);
        assertThat(rangeFirst.headers().firstValue(HttpHeaders.CONTENT_LENGTH).orElse("")).isEqualTo("128");
        assertThat(rangeFirst.body()).isEqualTo(Arrays.copyOfRange(sampleMp4, 0, 128));

        HttpResponse<byte[]> rangeMiddle = getVideoBytes(origin, sessionId, admin1AToken, "bytes=1024-2047");
        assertThat(rangeMiddle.statusCode()).isEqualTo(206);
        assertThat(rangeMiddle.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes 1024-2047/" + sampleMp4.length);
        assertThat(rangeMiddle.body()).isEqualTo(Arrays.copyOfRange(sampleMp4, 1024, 2048));

        HttpResponse<byte[]> rangeOpenEnd = getVideoBytes(origin, sessionId, admin1AToken, "bytes=3500-");
        assertThat(rangeOpenEnd.statusCode()).isEqualTo(206);
        assertThat(rangeOpenEnd.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes 3500-4095/" + sampleMp4.length);
        assertThat(rangeOpenEnd.body()).isEqualTo(Arrays.copyOfRange(sampleMp4, 3500, sampleMp4.length));

        HttpResponse<byte[]> rangeSuffix = getVideoBytes(origin, sessionId, admin1AToken, "bytes=-64");
        assertThat(rangeSuffix.statusCode()).isEqualTo(206);
        assertThat(rangeSuffix.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes 4032-4095/" + sampleMp4.length);
        assertThat(rangeSuffix.body()).isEqualTo(Arrays.copyOfRange(sampleMp4, sampleMp4.length - 64, sampleMp4.length));

        HttpResponse<byte[]> rangeClamped = getVideoBytes(origin, sessionId, admin1AToken, "bytes=4000-999999");
        assertThat(rangeClamped.statusCode()).isEqualTo(206);
        assertThat(rangeClamped.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                .isEqualTo("bytes 4000-4095/" + sampleMp4.length);
        assertThat(rangeClamped.body()).isEqualTo(Arrays.copyOfRange(sampleMp4, 4000, sampleMp4.length));

        // 7) 잘못된 Range -> 416 + Content-Range: bytes */length
        for (String badRange : List.of("bytes=4096-", "bytes=9999-10000", "bytes=500-100", "bytes=-0", "bytes=abc-def", "items=0-10")) {
            HttpResponse<byte[]> badRes = getVideoBytes(origin, sessionId, admin1AToken, badRange);
            assertThat(badRes.statusCode()).as("bad range: %s", badRange).isEqualTo(416);
            assertThat(badRes.headers().firstValue(HttpHeaders.CONTENT_RANGE).orElse(""))
                    .isEqualTo("bytes */" + sampleMp4.length);
        }

        // 8) 운영 DB 쓰기 없음 & 기존 V2 세션 비간섭 확인
        verify(app.getBean(ParkingRecordRepository.class), never()).saveAndFlush(any());
        verify(app.getBean(VehicleRepository.class), never()).saveAndFlush(any());
        assertThat(seat101.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);

        HttpResponse<String> v2Latest = http.send(
                HttpRequest.newBuilder(URI.create(origin + "/api/admin/wook-analysis/v2/sessions/latest?branchId=1"))
                        .timeout(Duration.ofSeconds(5))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1AToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
        assertThat(v2Latest.statusCode()).isEqualTo(204);
    }

    @Test
    void enforcesAuthBranchOwnerIsolationAndRegisteredLayoutValidation() throws Exception {
        // 미인증 401, 회원 403, 다른 지점 관리자 403
        assertThat(postCreateSession(origin, ZONE_1_ID, null, "v.mp4").statusCode()).isEqualTo(401);
        assertThat(postCreateSession(origin, ZONE_1_ID, memberToken, "v.mp4").statusCode()).isEqualTo(403);
        assertThat(postCreateSession(origin, ZONE_1_ID, admin2Token, "v.mp4").statusCode()).isEqualTo(403);

        // 등록 배치 없음 -> 422
        layoutStore.remove(ZONE_1_ID);
        HttpResponse<String> noLayout = postCreateSession(origin, ZONE_1_ID, admin1AToken, "v.mp4");
        assertThat(noLayout.statusCode()).isEqualTo(422);
        assertThat(jsonMapper.readTree(noLayout.body()).path("code").asString()).isEqualTo("LAYOUT_NOT_REGISTERED");

        // 주차면 불일치 -> 422
        layoutStore.put(ZONE_1_ID, WookZoneLayoutV2Entity.builder()
                .zoneId(ZONE_1_ID)
                .referenceWidth(1920)
                .referenceHeight(1080)
                .seatsJson("[{\"seat_id\":101,\"seat_no\":\"A-01\",\"polygon\":[[0.1,0.2],[0.2,0.2],[0.2,0.4],[0.1,0.4]]}]")
                .revision(1L)
                .build());
        HttpResponse<String> mismatch = postCreateSession(origin, ZONE_1_ID, admin1AToken, "v.mp4");
        assertThat(mismatch.statusCode()).isEqualTo(422);
        assertThat(jsonMapper.readTree(mismatch.body()).path("code").asString()).isEqualTo("LAYOUT_MISMATCH");

        // 정상 배치 복구 후 세션 완료 -> 다른 관리자·다른 지점은 조회/재생/취소 모두 403
        layoutStore.put(ZONE_1_ID, validZone1Layout());
        byte[] sampleMp4 = createSampleMp4Bytes(1024);
        pythonHandler = exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sid, 1, "ready",
                        "{\"result_id\":\"res-iso-1\",\"width\":1920,\"height\":1080,\"duration_ms\":5000,\"mime_type\":\"video/mp4\"}"));
            } else if ("GET".equals(method) && path.equals("/wook-live-parking/v1/results/res-iso-1/video")) {
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "video/mp4");
                exchange.sendResponseHeaders(200, sampleMp4.length);
                exchange.getResponseBody().write(sampleMp4);
            } else if ("DELETE".equals(method)) {
                // 이미 삭제된 404 응답도 안전하게 통과해야 함
                exchange.sendResponseHeaders(404, -1);
            }
        };

        String sessionId = jsonMapper.readTree(
                postCreateSession(origin, ZONE_1_ID, admin1AToken, "v.mp4").body()).path("session_id").asString();
        JsonNode ready = waitUntilTerminal(origin, sessionId, admin1AToken);
        assertThat(ready.path("status").asString()).isEqualTo("READY");

        assertThat(getStatus(origin, sessionId, null).statusCode()).isEqualTo(401);
        assertThat(getStatus(origin, sessionId, memberToken).statusCode()).isEqualTo(403);
        assertThat(getStatus(origin, sessionId, admin1BToken).statusCode()).isEqualTo(403);
        assertThat(getStatus(origin, sessionId, admin2Token).statusCode()).isEqualTo(403);

        assertThat(getVideoRaw(origin, sessionId, null, null).statusCode()).isEqualTo(401);
        assertThat(getVideoRaw(origin, sessionId, memberToken, null).statusCode()).isEqualTo(403);
        assertThat(getVideoRaw(origin, sessionId, admin1BToken, null).statusCode()).isEqualTo(403);
        assertThat(getVideoRaw(origin, sessionId, admin2Token, null).statusCode()).isEqualTo(403);

        assertThat(postCancel(origin, sessionId, admin1BToken).statusCode()).isEqualTo(403);
        assertThat(postCancel(origin, sessionId, admin2Token).statusCode()).isEqualTo(403);
        assertThat(getStatus(origin, "missing-session", admin1AToken).statusCode()).isEqualTo(404);
        assertThat(getVideoRaw(origin, "missing-session", admin1AToken, null).statusCode()).isEqualTo(404);
        assertThat(postCancel(origin, "missing-session", admin1AToken).statusCode()).isEqualTo(404);
    }

    @Test
    void abortsPythonConnectionAndCleansFilesOnCancelDuringAnalyzeAndDuringDownload() throws Exception {
        // Case 1: Python 분석 스트림 진행 중 취소
        CountDownLatch analyzeOpen = new CountDownLatch(1);
        CountDownLatch allowAnalyzeWrite = new CountDownLatch(1);
        CountDownLatch analyzeSocketAborted = new CountDownLatch(1);

        pythonHandler = exchange -> {
            String sid = extractField(currentRequestBody.get(), "session_id");
            startNdjson(exchange);
            writeLine(exchange, pyEvent(sid, 1, "progress",
                    "{\"stage\":\"PARKING\",\"processed_frames\":10,\"total_frames\":500}"));
            analyzeOpen.countDown();
            awaitLatch(allowAnalyzeWrite);
            try {
                byte[] flood = new byte[65536];
                for (int i = 0; i < 64; i++) {
                    exchange.getResponseBody().write(flood);
                    exchange.getResponseBody().flush();
                }
            } catch (IOException aborted) {
                analyzeSocketAborted.countDown();
            }
        };

        String sid1 = jsonMapper.readTree(
                postCreateSession(origin, ZONE_1_ID, admin1AToken, "p.mp4").body()).path("session_id").asString();
        assertThat(analyzeOpen.await(5, SECONDS)).isTrue();

        HttpResponse<String> cancel1 = postCancel(origin, sid1, admin1AToken);
        assertThat(cancel1.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(cancel1.body()).path("status").asString()).isEqualTo("CANCELED");
        // 멱등 재취소
        assertThat(postCancel(origin, sid1, admin1AToken).statusCode()).isEqualTo(200);

        allowAnalyzeWrite.countDown();
        assertThat(analyzeSocketAborted.await(5, SECONDS)).isTrue();
        assertDirEmptyEventually(inputTempDir);
        assertDirEmptyEventually(resultDir);
        assertThat(jsonMapper.readTree(getStatus(origin, sid1, admin1AToken).body()).path("status").asString())
                .isEqualTo("CANCELED");

        // Case 2: 결과 MP4 다운로드 도중 취소 -> 다운로드 소켓 중단, .part/.mp4 정리, Python DELETE 호출, READY 전환 차단
        CountDownLatch downloadOpen = new CountDownLatch(1);
        CountDownLatch allowDownloadWrite = new CountDownLatch(1);
        CountDownLatch downloadSocketAborted = new CountDownLatch(1);
        CountDownLatch deleteAfterCancel = new CountDownLatch(1);
        byte[] sampleMp4 = createSampleMp4Bytes(4096);

        pythonHandler = exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sid, 1, "ready",
                        "{\"result_id\":\"res-dl-cancel\",\"width\":1920,\"height\":1080,\"duration_ms\":5000,\"mime_type\":\"video/mp4\"}"));
            } else if ("GET".equals(method) && path.equals("/wook-live-parking/v1/results/res-dl-cancel/video")) {
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "video/mp4");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(sampleMp4, 0, 256);
                exchange.getResponseBody().flush();
                downloadOpen.countDown();
                awaitLatch(allowDownloadWrite);
                try {
                    byte[] flood = new byte[65536];
                    for (int i = 0; i < 64; i++) {
                        exchange.getResponseBody().write(flood);
                        exchange.getResponseBody().flush();
                    }
                } catch (IOException aborted) {
                    downloadSocketAborted.countDown();
                }
            } else if ("DELETE".equals(method) && path.equals("/wook-live-parking/v1/results/res-dl-cancel")) {
                deleteAfterCancel.countDown();
                exchange.sendResponseHeaders(204, -1);
            }
        };

        String sid2 = jsonMapper.readTree(
                postCreateSession(origin, ZONE_1_ID, admin1AToken, "p2.mp4").body()).path("session_id").asString();
        assertThat(downloadOpen.await(5, SECONDS)).isTrue();

        HttpResponse<String> cancel2 = postCancel(origin, sid2, admin1AToken);
        assertThat(cancel2.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(cancel2.body()).path("status").asString()).isEqualTo("CANCELED");

        allowDownloadWrite.countDown();
        assertThat(downloadSocketAborted.await(5, SECONDS)).isTrue();
        assertThat(deleteAfterCancel.await(5, SECONDS)).isTrue();
        assertDirEmptyEventually(inputTempDir);
        assertDirEmptyEventually(resultDir);

        JsonNode canceledStatus = jsonMapper.readTree(getStatus(origin, sid2, admin1AToken).body());
        assertThat(canceledStatus.path("status").asString()).isEqualTo("CANCELED");
        assertThat(canceledStatus.path("video_url").isNull()).isTrue();
        assertThat(getVideoRaw(origin, sid2, admin1AToken, null).statusCode()).isEqualTo(409);
    }

    @Test
    void rejectsUnsafeResultIdCorruptMp4AndToleratesPythonDeleteFailure() throws Exception {
        // 1) 경로 이탈/외부 URL 형태의 result_id 거부
        AtomicBoolean videoEndpointCalled = new AtomicBoolean(false);
        pythonHandler = exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sid, 1, "ready",
                        "{\"result_id\":\"../evil\",\"width\":1920,\"height\":1080,\"duration_ms\":1000,\"mime_type\":\"video/mp4\"}"));
            } else {
                videoEndpointCalled.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
        };
        String badIdSession = jsonMapper.readTree(
                postCreateSession(origin, ZONE_1_ID, admin1AToken, "a.mp4").body()).path("session_id").asString();
        JsonNode badIdStatus = waitUntilTerminal(origin, badIdSession, admin1AToken);
        assertThat(badIdStatus.path("status").asString()).isEqualTo("FAILED");
        assertThat(badIdStatus.path("error").path("code").asString()).isEqualTo("INVALID_RESULT_ID");
        assertThat(videoEndpointCalled.get()).isFalse();
        assertDirEmptyEventually(inputTempDir);
        assertDirEmptyEventually(resultDir);

        // 2) 손상된 MP4 파일(ftyp 헤더 없음) 거부 및 불완전 파일 정리
        pythonHandler = exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sid, 1, "ready",
                        "{\"result_id\":\"res-corrupt\",\"width\":1920,\"height\":1080,\"duration_ms\":1000,\"mime_type\":\"video/mp4\"}"));
            } else if ("GET".equals(method) && path.equals("/wook-live-parking/v1/results/res-corrupt/video")) {
                byte[] garbage = "NOT_A_VALID_MP4_FILE_PAYLOAD".getBytes(UTF_8);
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "video/mp4");
                exchange.sendResponseHeaders(200, garbage.length);
                exchange.getResponseBody().write(garbage);
            } else {
                exchange.sendResponseHeaders(204, -1);
            }
        };
        String corruptSession = jsonMapper.readTree(
                postCreateSession(origin, ZONE_1_ID, admin1AToken, "b.mp4").body()).path("session_id").asString();
        JsonNode corruptStatus = waitUntilTerminal(origin, corruptSession, admin1AToken);
        assertThat(corruptStatus.path("status").asString()).isEqualTo("FAILED");
        assertThat(corruptStatus.path("error").path("code").asString()).isEqualTo("INVALID_RESULT_VIDEO");
        assertDirEmptyEventually(resultDir);

        // 3) Python DELETE가 500 실패해도 이미 확보된 Spring 결과 영상은 READY와 재생이 유지된다.
        byte[] sampleMp4 = createSampleMp4Bytes(1024);
        pythonHandler = exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                String sid = extractField(currentRequestBody.get(), "session_id");
                startNdjson(exchange);
                writeLine(exchange, pyEvent(sid, 1, "ready",
                        "{\"result_id\":\"res-del-fail\",\"width\":1920,\"height\":1080,\"duration_ms\":1000,\"mime_type\":\"video/mp4\"}"));
            } else if ("GET".equals(method) && path.equals("/wook-live-parking/v1/results/res-del-fail/video")) {
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "video/mp4");
                exchange.sendResponseHeaders(200, sampleMp4.length);
                exchange.getResponseBody().write(sampleMp4);
            } else if ("DELETE".equals(method)) {
                exchange.sendResponseHeaders(500, -1);
            }
        };
        String resilientSession = jsonMapper.readTree(
                postCreateSession(origin, ZONE_1_ID, admin1AToken, "c.mp4").body()).path("session_id").asString();
        JsonNode resilientStatus = waitUntilTerminal(origin, resilientSession, admin1AToken);
        assertThat(resilientStatus.path("status").asString()).isEqualTo("READY");
        assertThat(getVideoBytes(origin, resilientSession, admin1AToken, null).body()).isEqualTo(sampleMp4);
    }

    @Test
    void enforcesConcurrencyLimitAndCleansUpExpiredResultFilesAfterRetention() throws Exception {
        Path limitedInput = Files.createDirectories(tempRoot.resolve("limited-input"));
        Path limitedResults = Files.createDirectories(tempRoot.resolve("limited-results"));

        try (ConfigurableApplicationContext limitedApp = bootApp(1, 1, "PT0.1S", limitedInput, limitedResults)) {
            wireRepositoryMocks(limitedApp);
            String limitedOrigin = "http://127.0.0.1:"
                    + limitedApp.getEnvironment().getRequiredProperty("local.server.port");

            CountDownLatch holding = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            byte[] sampleMp4 = createSampleMp4Bytes(1024);

            pythonHandler = exchange -> {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getPath();
                if ("POST".equals(method) && path.equals(WookLiveParkingPythonClient.ANALYZE_PATH)) {
                    String sid = extractField(currentRequestBody.get(), "session_id");
                    startNdjson(exchange);
                    holding.countDown();
                    awaitLatch(release);
                    writeLine(exchange, pyEvent(sid, 1, "ready",
                            "{\"result_id\":\"res-ret-1\",\"width\":1920,\"height\":1080,\"duration_ms\":1000,\"mime_type\":\"video/mp4\"}"));
                } else if ("GET".equals(method) && path.equals("/wook-live-parking/v1/results/res-ret-1/video")) {
                    exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "video/mp4");
                    exchange.sendResponseHeaders(200, sampleMp4.length);
                    exchange.getResponseBody().write(sampleMp4);
                } else {
                    exchange.sendResponseHeaders(204, -1);
                }
            };

            HttpResponse<String> first = postCreateSession(limitedOrigin, ZONE_1_ID, admin1AToken, "f1.mp4");
            assertThat(first.statusCode()).isEqualTo(202);
            String firstId = jsonMapper.readTree(first.body()).path("session_id").asString();
            assertThat(holding.await(5, SECONDS)).isTrue();

            // 동시 작업 한도(1) 초과 -> 429
            HttpResponse<String> second = postCreateSession(limitedOrigin, ZONE_1_ID, admin1AToken, "f2.mp4");
            assertThat(second.statusCode()).isEqualTo(429);
            assertThat(jsonMapper.readTree(second.body()).path("code").asString())
                    .isEqualTo("CONCURRENCY_LIMIT_EXCEEDED");

            // 첫 세션 완료 후에는 결과 MP4가 재생 가능하게 남아 있어야 함
            release.countDown();
            JsonNode done = waitUntilTerminal(limitedOrigin, firstId, admin1AToken);
            assertThat(done.path("status").asString()).isEqualTo("READY");
            assertThat(countRegularFiles(limitedResults)).isEqualTo(1);
            assertThat(getVideoBytes(limitedOrigin, firstId, admin1AToken, null).statusCode()).isEqualTo(200);

            // 보관 기간(100ms) 경과 후 정리 실행 시 결과 MP4와 세션이 회수되어야 함
            Thread.sleep(200);
            ReflectionTestUtils.invokeMethod(limitedApp.getBean(WookLiveParkingService.class), "cleanupExpiredSessions");
            assertDirEmptyEventually(limitedResults);
            assertThat(getStatus(limitedOrigin, firstId, admin1AToken).statusCode()).isEqualTo(404);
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

        reset(adminRepo, zoneRepo, seatRepo, layoutRepo, branchRepo, recordRepo, vehicleRepo);

        when(adminRepo.findById(ADMIN_1A_ID)).thenReturn(Optional.of(admin1A));
        when(adminRepo.findById(ADMIN_1B_ID)).thenReturn(Optional.of(admin1B));
        when(adminRepo.findById(ADMIN_2_ID)).thenReturn(Optional.of(admin2));
        when(branchRepo.findById(BRANCH_1_ID)).thenReturn(Optional.of(branch1));
        when(branchRepo.findById(BRANCH_2_ID)).thenReturn(Optional.of(branch2));
        when(zoneRepo.findById(ZONE_1_ID)).thenReturn(Optional.of(zone1));
        when(zoneRepo.findById(ZONE_2_ID)).thenReturn(Optional.of(zone2));
        when(seatRepo.findAllByZone_ZoneId(anyLong()))
                .thenAnswer(inv -> seatsByZone.getOrDefault(inv.getArgument(0, Long.class), List.of()));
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

    private static byte[] createSampleMp4Bytes(int size) {
        byte[] data = new byte[Math.max(32, size)];
        // Valid ISO BMFF ftyp box: size=24, type="ftyp", major_brand="isom"
        data[0] = 0;
        data[1] = 0;
        data[2] = 0;
        data[3] = 24;
        data[4] = 'f';
        data[5] = 't';
        data[6] = 'y';
        data[7] = 'p';
        data[8] = 'i';
        data[9] = 's';
        data[10] = 'o';
        data[11] = 'm';
        for (int i = 24; i < data.length; i++) {
            data[i] = (byte) ((i * 31 + 7) & 0xFF);
        }
        return data;
    }

    private HttpResponse<String> postCreateSession(
            String baseOrigin, long zoneId, String token, String filename) throws Exception {
        StringBuilder sb = new StringBuilder();
        appendFilePart(sb, "plateVideo", filename, "FAKE_PLATE_VIDEO");
        appendFilePart(sb, "parkingVideo", filename, "FAKE_PARKING_VIDEO");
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

    private HttpResponse<String> getStatus(String baseOrigin, String sessionId, String token) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseOrigin + BASE + "/sessions/" + sessionId))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<String> getVideoRaw(
            String baseOrigin, String sessionId, String token, String rangeHeader) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(baseOrigin + BASE + "/sessions/" + sessionId + "/video"))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (rangeHeader != null) {
            req.header(HttpHeaders.RANGE, rangeHeader);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private HttpResponse<byte[]> getVideoBytes(
            String baseOrigin, String sessionId, String token, String rangeHeader) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(baseOrigin + BASE + "/sessions/" + sessionId + "/video"))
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

    private HttpResponse<byte[]> headVideo(
            String baseOrigin, String sessionId, String token, String rangeHeader) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(baseOrigin + BASE + "/sessions/" + sessionId + "/video"))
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

    private JsonNode waitUntilStatusOrStage(
            String baseOrigin, String sessionId, String token, String expectedStatus, String expectedStage)
            throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> res = getStatus(baseOrigin, sessionId, token);
            assertThat(res.statusCode()).isEqualTo(200);
            last = jsonMapper.readTree(res.body());
            if (expectedStatus.equals(last.path("status").asString())
                    && expectedStage.equals(last.path("stage").asString())) {
                return last;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Expected status=" + expectedStatus + ", stage=" + expectedStage + " but got " + last);
    }

    private JsonNode waitUntilTerminal(String baseOrigin, String sessionId, String token) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> res = getStatus(baseOrigin, sessionId, token);
            assertThat(res.statusCode()).isEqualTo(200);
            last = jsonMapper.readTree(res.body());
            String st = last.path("status").asString();
            if ("READY".equals(st) || "FAILED".equals(st) || "CANCELED".equals(st)) {
                return last;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Did not reach terminal status in time: " + last);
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

    private static String pyEvent(String sessionId, long seq, String type, String dataJson) {
        return "{\"session_id\":\"" + sessionId
                + "\",\"seq\":" + seq
                + ",\"type\":\"" + type
                + "\",\"data\":" + dataJson.replace("\r", "").replace("\n", "")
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

    private static long countRegularFiles(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (var stream = Files.list(dir)) {
            return stream.filter(Files::isRegularFile).count();
        }
    }

    private static void assertDirEmptyEventually(Path dir) throws Exception {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            if (countRegularFiles(dir) == 0) {
                return;
            }
            Thread.sleep(40);
        }
        assertThat(countRegularFiles(dir)).as("directory %s should be empty", dir).isEqualTo(0);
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

    static class NoopTxManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() throws TransactionException {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
        }
    }

    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import({
            WookLiveParkingController.class,
            WookLiveParkingService.class,
            WookLiveParkingPythonClient.class,
            WookLiveZoneContextService.class,
            WookControllerV2.class,
            WookServiceV2.class,
            WookPersistenceV2Service.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class LiveParkingTestApplication {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new NoopTxManager();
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
        WookAnalysisResultV2Repository wookAnalysisResultV2Repository() {
            return mock(WookAnalysisResultV2Repository.class);
        }

        @Bean
        WookZoneLayoutV2Repository wookZoneLayoutV2Repository() {
            return mock(WookZoneLayoutV2Repository.class);
        }
    }
}
