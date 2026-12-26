package com.example.chagok.nagagi;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.nagagi.controller.NagagiController;
import com.example.chagok.nagagi.entity.NagagiDetectionEntity;
import com.example.chagok.nagagi.entity.NagagiExitIdempotencyEntity;
import com.example.chagok.nagagi.entity.NagagiFeeSnapshotEntity;
import com.example.chagok.nagagi.entity.NagagiPushDeliveryEntity;
import com.example.chagok.nagagi.entity.NagagiPushRequestEntity;
import com.example.chagok.nagagi.entity.NagagiSessionEntity;
import com.example.chagok.nagagi.repository.NagagiDetectionRepository;
import com.example.chagok.nagagi.repository.NagagiDomainQueryRepository;
import com.example.chagok.nagagi.repository.NagagiExitIdempotencyRepository;
import com.example.chagok.nagagi.repository.NagagiFeeSnapshotRepository;
import com.example.chagok.nagagi.repository.NagagiPushDeliveryRepository;
import com.example.chagok.nagagi.repository.NagagiPushRequestRepository;
import com.example.chagok.nagagi.repository.NagagiSessionRepository;
import com.example.chagok.nagagi.service.NagagiFeeCalculatorAdapter;
import com.example.chagok.nagagi.service.NagagiMediaStorageService;
import com.example.chagok.nagagi.service.NagagiPaymentIntegrationService;
import com.example.chagok.nagagi.service.NagagiPersistenceService;
import com.example.chagok.nagagi.service.NagagiPushService;
import com.example.chagok.nagagi.service.NagagiPythonClient;
import com.example.chagok.nagagi.service.NagagiSessionService;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.payment.model.entity.FeePolicyEntity;
import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;
import com.example.chagok.payment.repository.FeePolicyRepository;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.payment.service.FeeCalculator;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.google.firebase.messaging.Message;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class NagagiIntegrationTest {

    private static final String BASE = "/api/admin/nagagi/v1";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private HttpServer pythonStub;
    private volatile PythonHandler pythonHandler;

    private ConfigurableApplicationContext context;
    private int serverPort;
    private HttpClient httpClient;
    private JsonMapper jsonMapper;
    private JwtProvider jwtProvider;
    private Path tempStorageDir;

    private NagagiPaymentIntegrationService paymentIntegrationService;
    private FirebasePushSender firebasePushSender;

    // In-memory store backing mocked repositories
    private final AtomicReference<Instant> clockInstant = new AtomicReference<>();
    private final Map<String, NagagiSessionEntity> sessionStore = new ConcurrentHashMap<>();
    private final Map<Long, NagagiDetectionEntity> detectionStore = new ConcurrentHashMap<>();
    private final Map<Long, NagagiFeeSnapshotEntity> snapshotStore = new ConcurrentHashMap<>();
    private final Map<Long, NagagiPushRequestEntity> pushRequestStore = new ConcurrentHashMap<>();
    private final Map<Long, NagagiPushDeliveryEntity> pushDeliveryStore = new ConcurrentHashMap<>();
    private final List<NagagiExitIdempotencyEntity> exitIdemStore = new CopyOnWriteArrayList<>();

    private final Map<Long, ParkingRecordEntity> recordStore = new ConcurrentHashMap<>();
    private final Map<Long, VehicleEntity> vehicleStore = new ConcurrentHashMap<>();
    private final Map<Long, SeatEntity> seatStore = new ConcurrentHashMap<>();
    private final Map<Long, MemberEntity> memberStore = new ConcurrentHashMap<>();
    private final Map<Long, List<RegisterEntity>> registersByVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, PushInstallationEntity> installationStore = new ConcurrentHashMap<>();
    private final Map<Long, Integer> paidAmountByRecord = new ConcurrentHashMap<>();

    private final AtomicLong idSeq = new AtomicLong(1000L);

    private BranchEntity branch1;
    private BranchEntity branch2;
    private AdminEntity admin1;
    private AdminEntity admin2;
    private String admin1Token;
    private String admin2Token;
    private String memberToken;

    @FunctionalInterface
    interface PythonHandler {
        void handle(HttpExchange exchange, String sessionId) throws IOException;
    }

    @BeforeAll
    void startServers() throws Exception {
        tempStorageDir = Files.createTempDirectory("nagagi-it-storage-");
        clockInstant.set(LocalDateTime.of(2026, 12, 26, 12, 0, 0).atZone(SEOUL).toInstant());

        pythonStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonStub.setExecutor(Executors.newCachedThreadPool());
        pythonStub.createContext(NagagiPythonClient.PLATE_STREAM_PATH, exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            String bodyText = new String(reqBytes, UTF_8);
            String sessionId = extractMultipartField(bodyText, "sessionId");
            PythonHandler handler = this.pythonHandler;
            if (handler != null) {
                handler.handle(exchange, sessionId);
            } else {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            }
        });
        pythonStub.start();

        String pythonBaseUrl = "http://127.0.0.1:" + pythonStub.getAddress().getPort();
        TestBeanHolder.clockInstantRef = this.clockInstant;

        context = new SpringApplicationBuilder(TestConfig.class)
                .properties(
                        "server.port=0",
                        "jwt.secret=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU=",
                        "jwt.expiration-ms=3600000",
                        "app.plate-api.base-url=" + pythonBaseUrl,
                        "app.nagagi.python-base-url=" + pythonBaseUrl,
                        "app.nagagi.storage-dir=" + tempStorageDir.toAbsolutePath(),
                        "app.nagagi.progress-throttle-ms=0",
                        "app.nagagi.cleanup-interval=PT1H")
                .run("--server.port=0");

        serverPort = Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
        jsonMapper = context.getBean(JsonMapper.class);
        jwtProvider = context.getBean(JwtProvider.class);
        paymentIntegrationService = context.getBean(NagagiPaymentIntegrationService.class);
        firebasePushSender = context.getBean(FirebasePushSender.class);
        httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        branch1 = BranchEntity.builder()
                .branchId(1L).branchCode("GN").name("강남점").address("서울")
                .openTime(LocalTime.of(0, 0)).closeTime(LocalTime.of(23, 59))
                .status(BranchStatus.OPERATING).build();
        branch2 = BranchEntity.builder()
                .branchId(2L).branchCode("PG").name("판교점").address("경기")
                .openTime(LocalTime.of(0, 0)).closeTime(LocalTime.of(23, 59))
                .status(BranchStatus.OPERATING).build();

        admin1 = AdminEntity.builder().branch(branch1).loginId("admin1").password("pw").name("강남관리자").build();
        ReflectionTestUtils.setField(admin1, "adminId", 10L);
        admin2 = AdminEntity.builder().branch(branch2).loginId("admin2").password("pw").name("판교관리자").build();
        ReflectionTestUtils.setField(admin2, "adminId", 20L);

        admin1Token = jwtProvider.createToken(10L, LoginUser.ROLE_ADMIN);
        admin2Token = jwtProvider.createToken(20L, LoginUser.ROLE_ADMIN);
        memberToken = jwtProvider.createToken(99L, LoginUser.ROLE_MEMBER);
    }

    @AfterAll
    void stopServers() throws Exception {
        if (context != null) {
            context.close();
        }
        if (pythonStub != null) {
            pythonStub.stop(0);
        }
        if (tempStorageDir != null && Files.exists(tempStorageDir)) {
            try (var walk = Files.walk(tempStorageDir)) {
                for (Path p : walk.sorted((a, b) -> b.compareTo(a)).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @BeforeEach
    void resetState() {
        clockInstant.set(LocalDateTime.of(2026, 12, 26, 12, 0, 0).atZone(SEOUL).toInstant());
        sessionStore.clear();
        detectionStore.clear();
        snapshotStore.clear();
        pushRequestStore.clear();
        pushDeliveryStore.clear();
        exitIdemStore.clear();
        recordStore.clear();
        vehicleStore.clear();
        seatStore.clear();
        memberStore.clear();
        registersByVehicle.clear();
        installationStore.clear();
        paidAmountByRecord.clear();

        reset(firebasePushSender);
        when(firebasePushSender.isEnabled()).thenReturn(true);
        when(firebasePushSender.send(any(Message.class))).thenReturn(FirebasePushSender.SendResult.ACCEPTED);

        wireMockRepositories();
    }

    @Test
    void subscriberDisconnectDoesNotCancelAnalysisAndDuplicateOrRescanPreventsDuplicateSnapshotAndFcm()
            throws Exception {
        // Setup: EXITING 차량 (10:00 입차, 12:00 인식 -> 120분 - 일반회원 60분 무료 = 6,000원 UNPAID)
        MemberEntity member = seedMember(100L, MemberGrade.NORMAL);
        UUID webInstallId = UUID.randomUUID();
        UUID androidInstallId = UUID.randomUUID();
        seedInstallation(webInstallId, 100L, Platform.WEB, "secret-fid-web-1");
        seedInstallation(androidInstallId, 100L, Platform.ANDROID, "secret-fid-android-1");

        VehicleEntity vehicle = seedVehicle(200L, "12가3456", null);
        seedRegister(member, vehicle);
        ParkingRecordEntity record = seedRecord(
                300L, branch1, vehicle, null, LocalDateTime.of(2026, 12, 26, 10, 0, 0), RecordStatus.EXITING);

        CountDownLatch allowPythonContinue = new CountDownLatch(1);
        CountDownLatch startedSent = new CountDownLatch(1);

        pythonHandler = (exchange, sessionId) -> {
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":1,"type":"started","data":{}}""".formatted(sessionId));
                startedSent.countDown();
                allowPythonContinue.await(10, SECONDS);

                // 최초 확정 (서버 시각 12:00:00 기준) + 동일 seq 중복 + 동일 detectionId 중복
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":2,"type":"plate_confirmed","data":{"detectionId":"det-1","plateNumber":"12가 3456","videoTimeMs":1500,"confidence":0.97}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":2,"type":"plate_confirmed","data":{"detectionId":"det-1","plateNumber":"12가 3456","videoTimeMs":1500,"confidence":0.97}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":3,"type":"plate_confirmed","data":{"detectionId":"det-1","plateNumber":"12가 3456","videoTimeMs":1800,"confidence":0.98}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":4,"type":"completed","data":{}}""".formatted(sessionId));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        // 1) 세션 생성 (202)
        HttpResponse<String> createResp = postCreateSession(admin1Token, "req-1", "dummy-video-bytes-0123456789");
        assertThat(createResp.statusCode()).isEqualTo(202);
        JsonNode created = jsonMapper.readTree(createResp.body());
        String sessionId1 = created.path("sessionId").asString();
        assertThat(created.path("mediaUrl").asString()).isEqualTo(BASE + "/sessions/" + sessionId1 + "/media");

        assertThat(startedSent.await(5, SECONDS)).isTrue();

        // 2) 이벤트 구독 후 started 1건만 읽고 브라우저 연결 종료 (페이지 이동 시뮬레이션)
        HttpRequest subReq = HttpRequest.newBuilder()
                .uri(uri(BASE + "/sessions/" + sessionId1 + "/events?afterSeq=0"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                .GET().build();
        HttpResponse<InputStream> subResp = httpClient.send(subReq, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(subResp.statusCode()).isEqualTo(200);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(subResp.body(), UTF_8))) {
            String firstLine = reader.readLine();
            JsonNode ev = jsonMapper.readTree(firstLine);
            assertThat(ev.path("type").asString()).isEqualTo("started");
            assertThat(ev.path("seq").asLong()).isEqualTo(1L);
        } // 즉시 구독 스트림 종료!

        // 3) 구독 종료 후에도 Python 분석이 계속 진행되고 완료됨
        allowPythonContinue.countDown();
        JsonNode detail1 = waitForSessionStatus(admin1Token, sessionId1, "COMPLETED");
        assertThat(detail1.path("detections")).hasSize(1);
        JsonNode det = detail1.path("detections").get(0);
        assertThat(det.path("recognitionStatus").asString()).isEqualTo("CONFIRMED");
        assertThat(det.path("recognizedAt").asString()).isEqualTo("2026-12-26T12:00:00");
        assertThat(det.path("totalFee").asInt()).isEqualTo(6000);
        assertThat(det.path("amountDue").asInt()).isEqualTo(6000);
        assertThat(det.path("paymentState").asString()).isEqualTo("UNPAID");
        assertThat(det.path("canExit").asBoolean()).isTrue();
        // 민감 정보(FID)는 절대 응답에 노출되지 않음
        assertThat(detail1.toString()).doesNotContain("secret-fid-");

        // 4) 비동기 FCM 발송이 2개 기기(WEB + ANDROID)에 각 1회씩 완료되고 pushStatus=ACCEPTED 반영
        waitUntil(() -> "ACCEPTED".equals(getSessionDetail(admin1Token, sessionId1)
                .path("detections").get(0).path("pushStatus").asString()));
        ArgumentCaptor<Message> msgCaptor = ArgumentCaptor.forClass(Message.class);
        verify(firebasePushSender, times(2)).send(msgCaptor.capture());

        // 5) 1시간 뒤 다른 세션에서 같은 차량 재스캔 -> 기존 스냅샷(12:00:00, 6000원) 재사용 + FCM 추가 발송 0회!
        clockInstant.set(LocalDateTime.of(2026, 12, 26, 13, 0, 0).atZone(SEOUL).toInstant());
        pythonHandler = (exchange, sessionId) -> {
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":1,"type":"plate_confirmed","data":{"detectionId":"det-rescan","plateNumber":"12가3456","videoTimeMs":500,"confidence":0.99}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":2,"type":"completed","data":{}}""".formatted(sessionId));
            }
        };

        HttpResponse<String> createResp2 = postCreateSession(admin1Token, "req-2", "dummy-video-bytes-rescan");
        assertThat(createResp2.statusCode()).isEqualTo(202);
        String sessionId2 = jsonMapper.readTree(createResp2.body()).path("sessionId").asString();
        JsonNode detail2 = waitForSessionStatus(admin1Token, sessionId2, "COMPLETED");
        JsonNode det2 = detail2.path("detections").get(0);
        assertThat(det2.path("recognizedAt").asString()).isEqualTo("2026-12-26T12:00:00");
        assertThat(det2.path("totalFee").asInt()).isEqualTo(6000);
        assertThat(det2.path("pushStatus").asString()).isEqualTo("ACCEPTED");
        // 여전히 총 2회(재스캔 추가 발송 없음)
        verify(firebasePushSender, times(2)).send(any(Message.class));

        // 6) 재연결 afterSeq=1로 이후 이벤트만 재전송 확인
        HttpResponse<String> replayResp = httpClient.send(
                HttpRequest.newBuilder()
                        .uri(uri(BASE + "/sessions/" + sessionId1 + "/events?afterSeq=1"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(replayResp.statusCode()).isEqualTo(200);
        List<Long> replayedSeqs = Arrays.stream(replayResp.body().split("\n"))
                .filter(s -> !s.isBlank())
                .map(line -> jsonMapper.readTree(line).path("seq").asLong())
                .toList();
        assertThat(replayedSeqs).isNotEmpty().allMatch(seq -> seq > 1L);

        // 7) 미디어 Range(206) 및 잘못된 Range(416) 검증
        HttpResponse<byte[]> rangeResp = httpClient.send(
                HttpRequest.newBuilder()
                        .uri(uri(BASE + "/sessions/" + sessionId1 + "/media"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .header(HttpHeaders.RANGE, "bytes=0-9")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(rangeResp.statusCode()).isEqualTo(206);
        assertThat(rangeResp.body()).hasSize(10);

        HttpResponse<String> badRangeResp = httpClient.send(
                HttpRequest.newBuilder()
                        .uri(uri(BASE + "/sessions/" + sessionId1 + "/media"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .header(HttpHeaders.RANGE, "bytes=99999-100000")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(badRangeResp.statusCode()).isEqualTo(416);

        // 8) 미정산(UNPAID) EXITING 차량 관리자 최종 출차 성공 + 중복 클릭 멱등성 검증
        LocalDateTime adminExitTime = LocalDateTime.of(2026, 12, 26, 13, 5, 0);
        clockInstant.set(adminExitTime.atZone(SEOUL).toInstant());
        HttpResponse<String> exitResp1 = postAdminExit(admin1Token, sessionId1, "det-1", "exit-req-1");
        assertThat(exitResp1.statusCode()).isEqualTo(200);
        JsonNode exited1 = jsonMapper.readTree(exitResp1.body());
        assertThat(exited1.path("recordStatus").asString()).isEqualTo("EXITED");
        assertThat(exited1.path("exitTime").asString()).isEqualTo("2026-12-26T13:05:00");
        assertThat(exited1.path("totalFee").asInt()).isEqualTo(6000);
        assertThat(exited1.path("paymentState").asString()).isEqualTo("UNPAID"); // 미정산을 PAID로 꾸미지 않음
        assertThat(record.getFeeAmount()).isEqualTo(6000);
        assertThat(record.getPaymentState()).isEqualTo(PaymentState.UNPAID);

        // 시간이 흐른 뒤 다른 requestId로 중복 출차 클릭해도 exitTime을 덮어쓰지 않고 멱등 반환
        clockInstant.set(adminExitTime.plusMinutes(10).atZone(SEOUL).toInstant());
        HttpResponse<String> exitResp2 = postAdminExit(admin1Token, sessionId1, "det-1", "exit-req-2");
        assertThat(exitResp2.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(exitResp2.body()).path("exitTime").asString())
                .isEqualTo("2026-12-26T13:05:00");
    }

    @Test
    void adminCannotExitParkedRecordAndCrossBranchAccessIsBlocked() throws Exception {
        VehicleEntity parkedVehicle = seedVehicle(210L, "77사7777", null);
        ParkingRecordEntity parkedRecord = seedRecord(
                310L, branch1, parkedVehicle, null, LocalDateTime.of(2026, 12, 26, 10, 0, 0), RecordStatus.PARKED);

        pythonHandler = (exchange, sessionId) -> {
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":1,"type":"plate_confirmed","data":{"detectionId":"det-parked","plateNumber":"77사7777","videoTimeMs":900,"confidence":0.95}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":2,"type":"completed","data":{}}""".formatted(sessionId));
            }
        };

        HttpResponse<String> createResp = postCreateSession(admin1Token, "req-parked", "video-parked");
        String sessionId = jsonMapper.readTree(createResp.body()).path("sessionId").asString();
        JsonNode detail = waitForSessionStatus(admin1Token, sessionId, "COMPLETED");
        assertThat(detail.path("detections").get(0).path("canExit").asBoolean()).isFalse();

        // PARKED 상태 관리자 출차 -> 409 차단
        HttpResponse<String> blockedExit = postAdminExit(admin1Token, sessionId, "det-parked", "exit-parked-1");
        assertThat(blockedExit.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(blockedExit.body()).path("code").asString()).isEqualTo("INVALID_RECORD_STATUS");
        assertThat(parkedRecord.getStatus()).isEqualTo(RecordStatus.PARKED);
        assertThat(parkedRecord.getExitTime()).isNull();

        // 타 지점 관리자(admin2, branch2) 접근 -> 모든 엔드포인트 403 차단
        assertThat(getRaw(admin2Token, BASE + "/sessions/" + sessionId).statusCode()).isEqualTo(403);
        assertThat(getRaw(admin2Token, BASE + "/sessions/" + sessionId + "/events?afterSeq=0").statusCode()).isEqualTo(403);
        assertThat(getRaw(admin2Token, BASE + "/sessions/" + sessionId + "/media").statusCode()).isEqualTo(403);
        assertThat(postAdminExit(admin2Token, sessionId, "det-parked", "x-req").statusCode()).isEqualTo(403);
        assertThat(postCancel(admin2Token, sessionId).statusCode()).isEqualTo(403);

        // 일반 회원 접근도 AccessChecker에 의해 403 차단
        assertThat(getRaw(memberToken, BASE + "/sessions/" + sessionId).statusCode()).isEqualTo(403);
    }

    @Test
    void appPaymentDoneRaceBeforeAdminExitIsIdempotentAndPreservesApprovedAt() throws Exception {
        MemberEntity member = seedMember(120L, MemberGrade.NORMAL);
        VehicleEntity vehicle = seedVehicle(220L, "88아8888", null);
        seedRegister(member, vehicle);
        ParkingRecordEntity record = seedRecord(
                320L, branch1, vehicle, null, LocalDateTime.of(2026, 12, 26, 10, 0, 0), RecordStatus.EXITING);

        pythonHandler = (exchange, sessionId) -> {
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":1,"type":"plate_confirmed","data":{"detectionId":"det-race","plateNumber":"88아8888","videoTimeMs":600,"confidence":0.99}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":2,"type":"completed","data":{}}""".formatted(sessionId));
            }
        };

        String sessionId = jsonMapper.readTree(
                postCreateSession(admin1Token, "req-race", "video-race").body()).path("sessionId").asString();
        waitForSessionStatus(admin1Token, sessionId, "COMPLETED");

        // 앱 결제 승인 성공 -> 12:03:00에 자동 출차 선행
        LocalDateTime approvedAt = LocalDateTime.of(2026, 12, 26, 12, 3, 0);
        paidAmountByRecord.put(320L, 6000);
        PaymentEntity done = PaymentEntity.builder()
                .orderId("ORD-RACE-1").orderName("주차요금")
                .record(record).member(member).amount(6000)
                .paidUntil(LocalDateTime.of(2026, 12, 26, 12, 0, 0))
                .status(PaymentStatus.READY).build();
        done.markDone("pk-race-1", approvedAt);
        paymentIntegrationService.onPaymentConfirmed(done);

        // 직후 12:04:00에 관리자가 출차 버튼을 눌러도 멱등 반환되며 exitTime은 12:03:00 유지
        clockInstant.set(LocalDateTime.of(2026, 12, 26, 12, 4, 0).atZone(SEOUL).toInstant());
        HttpResponse<String> exitResp = postAdminExit(admin1Token, sessionId, "det-race", "exit-race-1");
        assertThat(exitResp.statusCode()).isEqualTo(200);
        JsonNode body = jsonMapper.readTree(exitResp.body());
        assertThat(body.path("recordStatus").asString()).isEqualTo("EXITED");
        assertThat(body.path("paymentState").asString()).isEqualTo("PAID");
        assertThat(body.path("exitTime").asString()).isEqualTo("2026-12-26T12:03:00");
    }

    @Test
    void multipleOpenRecordsConflictAndPythonFailureAndFcmUnknownDoNotBreakRules() throws Exception {
        // 1) 미출차 기록 2건 충돌 차량 -> 임의 선택 금지, recordId=null + blockReason
        VehicleEntity conflictCar = seedVehicle(230L, "99자9999", null);
        seedRecord(330L, branch1, conflictCar, null, LocalDateTime.of(2026, 12, 26, 9, 0, 0), RecordStatus.EXITING);
        seedRecord(331L, branch1, conflictCar, null, LocalDateTime.of(2026, 12, 26, 10, 0, 0), RecordStatus.EXITING);

        // 2) FCM 호출 중 예외 발생(UNKNOWN) 차량 -> 재발송 금지 및 미정산 출차 허용
        MemberEntity memberU = seedMember(130L, MemberGrade.NORMAL);
        seedInstallation(UUID.randomUUID(), 130L, Platform.ANDROID, "secret-fid-unknown");
        VehicleEntity carU = seedVehicle(231L, "90차9090", null);
        seedRegister(memberU, carU);
        seedRecord(332L, branch1, carU, null, LocalDateTime.of(2026, 12, 26, 10, 0, 0), RecordStatus.EXITING);
        when(firebasePushSender.send(any(Message.class))).thenThrow(new RuntimeException("network reset"));

        pythonHandler = (exchange, sessionId) -> {
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":1,"type":"plate_confirmed","data":{"detectionId":"det-conflict","plateNumber":"99자9999","videoTimeMs":400,"confidence":0.95}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":2,"type":"plate_confirmed","data":{"detectionId":"det-unknown","plateNumber":"90차9090","videoTimeMs":800,"confidence":0.96}}""".formatted(sessionId));
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":3,"type":"completed","data":{}}""".formatted(sessionId));
            }
        };

        String sessionId = jsonMapper.readTree(
                postCreateSession(admin1Token, "req-edge-1", "video-edge").body()).path("sessionId").asString();
        JsonNode detail = waitForSessionStatus(admin1Token, sessionId, "COMPLETED");
        JsonNode conflictDet = detail.path("detections").get(0);
        assertThat(conflictDet.path("recordId").isNull()).isTrue();
        assertThat(conflictDet.path("canExit").asBoolean()).isFalse();
        assertThat(conflictDet.path("blockReason").asString()).contains("충돌");

        waitUntil(() -> "UNKNOWN".equals(getSessionDetail(admin1Token, sessionId)
                .path("detections").get(1).path("pushStatus").asString()));
        // UNKNOWN이어도 미정산 관리자 출차는 가능해야 함
        HttpResponse<String> exitUnknown = postAdminExit(admin1Token, sessionId, "det-unknown", "exit-u-1");
        assertThat(exitUnknown.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(exitUnknown.body()).path("recordStatus").asString()).isEqualTo("EXITED");

        // 3) Python 장애(HTTP 500) -> FAILED (절대 COMPLETED로 표시하지 않음)
        pythonHandler = (exchange, sid) -> {
            byte[] err = "{\"code\":\"OCR_CRASH\",\"message\":\"crash\"}".getBytes(UTF_8);
            exchange.sendResponseHeaders(500, err.length);
            exchange.getResponseBody().write(err);
            exchange.close();
        };
        String failedSid = jsonMapper.readTree(
                postCreateSession(admin1Token, "req-fail-1", "video-fail").body()).path("sessionId").asString();
        JsonNode failedDetail = waitForSessionStatus(admin1Token, failedSid, "FAILED");
        assertThat(failedDetail.path("analysisStatus").asString()).isEqualTo("FAILED");

        // 4) 명시적 cancel 요청 -> 실행 중 Python 스트림 중단 및 CANCELED 확정
        CountDownLatch cancelStarted = new CountDownLatch(1);
        CountDownLatch holdStream = new CountDownLatch(1);
        pythonHandler = (exchange, sid) -> {
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                writeLine(out, """
                        {"schemaVersion":1,"sessionId":"%s","seq":1,"type":"started","data":{}}""".formatted(sid));
                cancelStarted.countDown();
                holdStream.await(10, SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        String cancelSid = jsonMapper.readTree(
                postCreateSession(admin1Token, "req-cancel-1", "video-cancel").body()).path("sessionId").asString();
        assertThat(cancelStarted.await(5, SECONDS)).isTrue();
        HttpResponse<String> cancelResp = postCancel(admin1Token, cancelSid);
        assertThat(cancelResp.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(cancelResp.body()).path("analysisStatus").asString()).isEqualTo("CANCELED");
        holdStream.countDown();
        assertThat(waitForSessionStatus(admin1Token, cancelSid, "CANCELED").path("analysisStatus").asString())
                .isEqualTo("CANCELED");
    }

    // --- HTTP & Mock Wiring Helpers ---

    private HttpResponse<String> postCreateSession(String token, String requestId, String videoContent)
            throws Exception {
        String boundary = "----NagagiBoundary" + UUID.randomUUID();
        String multipart = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"requestId\"\r\n\r\n"
                + requestId + "\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"gate.mp4\"\r\n"
                + "Content-Type: video/mp4\r\n\r\n"
                + videoContent + "\r\n"
                + "--" + boundary + "--\r\n";

        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(BASE + "/sessions"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(multipart, UTF_8))
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postAdminExit(String token, String sessionId, String detectionId, String requestId)
            throws Exception {
        String json = "{\"requestId\":\"" + requestId + "\"}";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(BASE + "/sessions/" + sessionId + "/detections/" + detectionId + "/exit"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, UTF_8))
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postCancel(String token, String sessionId) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(BASE + "/sessions/" + sessionId + "/cancel"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getRaw(String token, String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(path))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .GET().build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode getSessionDetail(String token, String sessionId) throws Exception {
        HttpResponse<String> resp = getRaw(token, BASE + "/sessions/" + sessionId);
        assertThat(resp.statusCode()).isEqualTo(200);
        return jsonMapper.readTree(resp.body());
    }

    private JsonNode waitForSessionStatus(String token, String sessionId, String expectedStatus) throws Exception {
        long deadline = System.currentTimeMillis() + 8000L;
        JsonNode latest = null;
        while (System.currentTimeMillis() < deadline) {
            latest = getSessionDetail(token, sessionId);
            if (expectedStatus.equals(latest.path("analysisStatus").asString())) {
                return latest;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Timed out waiting for status=" + expectedStatus + ", last=" + latest);
    }

    private void waitUntil(CheckedBooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Condition not met before timeout");
    }

    @FunctionalInterface
    interface CheckedBooleanSupplier {
        boolean getAsBoolean() throws Exception;
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + serverPort + path);
    }

    private static void writeLine(java.io.OutputStream out, String line) throws IOException {
        out.write((line + "\n").getBytes(UTF_8));
        out.flush();
    }

    private static String extractMultipartField(String body, String fieldName) {
        String marker = "name=\"" + fieldName + "\"";
        int idx = body.indexOf(marker);
        if (idx < 0) {
            return "";
        }
        int start = body.indexOf("\r\n\r\n", idx);
        if (start < 0) {
            return "";
        }
        start += 4;
        int end = body.indexOf("\r\n--", start);
        return end < 0 ? body.substring(start).trim() : body.substring(start, end).trim();
    }

    private MemberEntity seedMember(Long id, MemberGrade grade) {
        MemberEntity m = MemberEntity.builder()
                .loginId("member-" + id).password("pw").name("회원" + id).phone("010-1234-5678")
                .grade(grade).status(MemberStatus.ACTIVE).build();
        ReflectionTestUtils.setField(m, "memberId", id);
        memberStore.put(id, m);
        return m;
    }

    private void seedInstallation(UUID id, Long memberId, Platform platform, String fid) {
        installationStore.put(id, PushInstallationEntity.builder()
                .installationId(id).memberId(memberId).platform(platform).fid(fid)
                .updatedAt(Instant.now()).build());
    }

    private VehicleEntity seedVehicle(Long id, String plate, SeatEntity seat) {
        VehicleEntity v = new VehicleEntity(plate, null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(v, "vehicleId", id);
        v.changeParkingSeat(seat);
        vehicleStore.put(id, v);
        return v;
    }

    private void seedRegister(MemberEntity member, VehicleEntity vehicle) {
        registersByVehicle.computeIfAbsent(vehicle.getVehicleId(), k -> new ArrayList<>())
                .add(new RegisterEntity(member, vehicle));
    }

    private ParkingRecordEntity seedRecord(
            Long id, BranchEntity branch, VehicleEntity vehicle, SeatEntity seat,
            LocalDateTime entryTime, RecordStatus status) {
        ParkingRecordEntity r = ParkingRecordEntity.builder()
                .branch(branch).vehicle(vehicle).seat(seat)
                .entryTime(entryTime).exitTime(null).status(status).build();
        ReflectionTestUtils.setField(r, "recordId", id);
        recordStore.put(id, r);
        return r;
    }

    private void wireMockRepositories() {
        AdminRepository adminRepo = context.getBean(AdminRepository.class);
        NagagiSessionRepository sessRepo = context.getBean(NagagiSessionRepository.class);
        NagagiDetectionRepository detRepo = context.getBean(NagagiDetectionRepository.class);
        NagagiFeeSnapshotRepository snapRepo = context.getBean(NagagiFeeSnapshotRepository.class);
        NagagiPushRequestRepository pushReqRepo = context.getBean(NagagiPushRequestRepository.class);
        NagagiPushDeliveryRepository pushDelRepo = context.getBean(NagagiPushDeliveryRepository.class);
        NagagiExitIdempotencyRepository idemRepo = context.getBean(NagagiExitIdempotencyRepository.class);
        NagagiDomainQueryRepository domainRepo = context.getBean(NagagiDomainQueryRepository.class);
        VehicleRepository vehicleRepo = context.getBean(VehicleRepository.class);
        ParkingRecordRepository recordRepo = context.getBean(ParkingRecordRepository.class);
        SeatRepository seatRepo = context.getBean(SeatRepository.class);
        MemberRepository memberRepo = context.getBean(MemberRepository.class);
        PushInstallationRepository installRepo = context.getBean(PushInstallationRepository.class);
        FeePolicyRepository feePolicyRepo = context.getBean(FeePolicyRepository.class);
        PaymentRepository paymentRepo = context.getBean(PaymentRepository.class);

        reset(adminRepo, sessRepo, detRepo, snapRepo, pushReqRepo, pushDelRepo, idemRepo,
                domainRepo, vehicleRepo, recordRepo, seatRepo, memberRepo, installRepo, feePolicyRepo, paymentRepo);

        when(adminRepo.findById(10L)).thenReturn(Optional.of(admin1));
        when(adminRepo.findById(20L)).thenReturn(Optional.of(admin2));

        FeePolicyEntity policy1 = FeePolicyEntity.builder()
                .branch(branch1).graceFreeMinutes(30).unitMinutes(10).unitPrice(1000)
                .dailyMax(30000).exitGraceMinutes(15).memberFreeMinutes(60).vipFreeMinutes(120).build();
        when(feePolicyRepo.findByBranch_BranchId(1L)).thenReturn(Optional.of(policy1));

        when(sessRepo.saveAndFlush(any())).thenAnswer(inv -> {
            NagagiSessionEntity e = inv.getArgument(0);
            sessionStore.put(e.getSessionId(), e);
            return e;
        });
        when(sessRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(sessionStore.get(inv.getArgument(0))));
        when(sessRepo.findByAdminIdAndBranchIdAndRequestId(anyLong(), anyLong(), anyString())).thenAnswer(inv -> {
            Long a = inv.getArgument(0);
            Long b = inv.getArgument(1);
            String r = inv.getArgument(2);
            return sessionStore.values().stream()
                    .filter(s -> s.getAdminId().equals(a) && s.getBranchId().equals(b) && s.getRequestId().equals(r))
                    .findFirst();
        });
        when(sessRepo.findFirstByAdminIdAndBranchIdOrderByCreatedAtDesc(anyLong(), anyLong())).thenAnswer(inv -> {
            Long a = inv.getArgument(0);
            Long b = inv.getArgument(1);
            return sessionStore.values().stream()
                    .filter(s -> s.getAdminId().equals(a) && s.getBranchId().equals(b))
                    .max((x, y) -> x.getCreatedAt().compareTo(y.getCreatedAt()));
        });
        when(sessRepo.findByAnalysisStatusIn(any())).thenReturn(List.of());
        when(sessRepo.findSessionsWithExpiredMedia(any())).thenReturn(List.of());
        when(sessRepo.findFinishedSessionsWithMediaOldestFirst()).thenReturn(List.of());
        when(sessRepo.findSessionsEligibleForExpiration(any())).thenReturn(List.of());

        when(detRepo.saveAndFlush(any())).thenAnswer(inv -> {
            NagagiDetectionEntity e = inv.getArgument(0);
            if (e.getId() == null) {
                ReflectionTestUtils.setField(e, "id", idSeq.incrementAndGet());
            }
            detectionStore.put(e.getId(), e);
            return e;
        });
        when(detRepo.findAllBySessionIdOrderByIdAsc(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            return detectionStore.values().stream()
                    .filter(d -> d.getSessionId().equals(sid))
                    .sorted((a, b) -> Long.compare(a.getId(), b.getId()))
                    .toList();
        });
        when(detRepo.findBySessionIdAndDetectionId(anyString(), anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            String did = inv.getArgument(1);
            return detectionStore.values().stream()
                    .filter(d -> d.getSessionId().equals(sid) && d.getDetectionId().equals(did))
                    .findFirst();
        });
        when(detRepo.findBySessionIdAndSourceSeq(anyString(), anyLong())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            long seq = inv.getArgument(1);
            return detectionStore.values().stream()
                    .filter(d -> d.getSessionId().equals(sid) && d.getSourceSeq() == seq)
                    .findFirst();
        });
        when(detRepo.findAllByRecordId(anyLong())).thenAnswer(inv -> {
            Long rid = inv.getArgument(0);
            return detectionStore.values().stream().filter(d -> rid.equals(d.getRecordId())).toList();
        });

        when(snapRepo.saveAndFlush(any())).thenAnswer(inv -> {
            NagagiFeeSnapshotEntity e = inv.getArgument(0);
            if (e.getSnapshotId() == null) {
                ReflectionTestUtils.setField(e, "snapshotId", idSeq.incrementAndGet());
            }
            snapshotStore.put(e.getSnapshotId(), e);
            return e;
        });
        when(snapRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(snapshotStore.get(inv.getArgument(0))));
        when(snapRepo.findByRecordId(anyLong())).thenAnswer(inv -> {
            Long rid = inv.getArgument(0);
            return snapshotStore.values().stream().filter(s -> s.getRecordId().equals(rid)).findFirst();
        });
        when(snapRepo.findByRecordIdForUpdate(anyLong())).thenAnswer(inv -> {
            Long rid = inv.getArgument(0);
            return snapshotStore.values().stream().filter(s -> s.getRecordId().equals(rid)).findFirst();
        });

        when(pushReqRepo.saveAndFlush(any())).thenAnswer(inv -> {
            NagagiPushRequestEntity e = inv.getArgument(0);
            if (e.getPushRequestId() == null) {
                ReflectionTestUtils.setField(e, "pushRequestId", idSeq.incrementAndGet());
            }
            pushRequestStore.put(e.getPushRequestId(), e);
            return e;
        });
        when(pushReqRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(pushRequestStore.get(inv.getArgument(0))));
        when(pushReqRepo.findByRecordIdAndSnapshotId(anyLong(), anyLong())).thenAnswer(inv -> {
            Long rid = inv.getArgument(0);
            Long sid = inv.getArgument(1);
            return pushRequestStore.values().stream()
                    .filter(p -> p.getRecordId().equals(rid) && p.getSnapshotId().equals(sid))
                    .findFirst();
        });
        when(pushReqRepo.findFirstByRecordIdOrderByPushRequestIdDesc(anyLong())).thenAnswer(inv -> {
            Long rid = inv.getArgument(0);
            return pushRequestStore.values().stream()
                    .filter(p -> p.getRecordId().equals(rid))
                    .max((a, b) -> Long.compare(a.getPushRequestId(), b.getPushRequestId()));
        });
        when(pushReqRepo.findByStatusIn(any())).thenReturn(List.of());

        when(pushDelRepo.saveAndFlush(any())).thenAnswer(inv -> {
            NagagiPushDeliveryEntity e = inv.getArgument(0);
            if (e.getDeliveryId() == null) {
                ReflectionTestUtils.setField(e, "deliveryId", idSeq.incrementAndGet());
            }
            pushDeliveryStore.put(e.getDeliveryId(), e);
            return e;
        });
        when(pushDelRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(pushDeliveryStore.get(inv.getArgument(0))));
        when(pushDelRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(pushDeliveryStore.get(inv.getArgument(0))));
        when(pushDelRepo.findAllByPushRequestIdOrderByDeliveryIdAsc(anyLong())).thenAnswer(inv -> {
            Long pid = inv.getArgument(0);
            return pushDeliveryStore.values().stream()
                    .filter(d -> d.getPushRequestId().equals(pid))
                    .sorted((a, b) -> Long.compare(a.getDeliveryId(), b.getDeliveryId()))
                    .toList();
        });

        when(idemRepo.saveAndFlush(any())).thenAnswer(inv -> {
            NagagiExitIdempotencyEntity e = inv.getArgument(0);
            exitIdemStore.add(e);
            return e;
        });
        when(idemRepo.findByAdminIdAndSessionIdAndDetectionIdAndRequestId(anyLong(), anyString(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    Long a = inv.getArgument(0);
                    String s = inv.getArgument(1);
                    String d = inv.getArgument(2);
                    String r = inv.getArgument(3);
                    return exitIdemStore.stream()
                            .filter(e -> e.getAdminId().equals(a) && e.getSessionId().equals(s)
                                    && e.getDetectionId().equals(d) && e.getRequestId().equals(r))
                            .findFirst();
                });

        when(vehicleRepo.findByPlateIgnoreSpace(anyString())).thenAnswer(inv -> {
            String plate = inv.getArgument(0);
            return vehicleStore.values().stream()
                    .filter(v -> v.getPlateNumber().replace(" ", "").equals(plate))
                    .findFirst();
        });
        when(vehicleRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(vehicleStore.get(inv.getArgument(0))));
        when(vehicleRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        when(recordRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(recordStore.get(inv.getArgument(0))));
        when(recordRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(recordRepo.findOpenRecordsBySeat(anyLong())).thenReturn(List.of());

        when(domainRepo.findRecordByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(recordStore.get(inv.getArgument(0))));
        when(domainRepo.findOpenRecordsWithDetails(anyLong(), anyLong())).thenAnswer(inv -> {
            Long bid = inv.getArgument(0);
            Long vid = inv.getArgument(1);
            return recordStore.values().stream()
                    .filter(r -> r.getBranch().getBranchId().equals(bid)
                            && r.getVehicle().getVehicleId().equals(vid)
                            && r.getExitTime() == null)
                    .toList();
        });
        when(domainRepo.findApprovedRegistersByVehicleId(anyLong())).thenAnswer(inv ->
                registersByVehicle.getOrDefault(inv.getArgument(0), List.of()));
        when(domainRepo.findPushInstallationsByMemberId(anyLong())).thenAnswer(inv -> {
            Long mid = inv.getArgument(0);
            return installationStore.values().stream().filter(i -> i.getMemberId().equals(mid)).toList();
        });

        when(memberRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(memberStore.get(inv.getArgument(0))));
        when(installRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(installationStore.get(inv.getArgument(0))));
        when(seatRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        when(paymentRepo.sumDoneAmount(anyLong())).thenAnswer(inv -> paidAmountByRecord.getOrDefault(inv.getArgument(0), 0));
        when(paymentRepo.findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(anyLong(), any()))
                .thenReturn(Optional.empty());
    }

    static class TestBeanHolder {
        static AtomicReference<Instant> clockInstantRef;
    }

    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class})
    @EnableTransactionManagement
    @Import({
            SecurityConfig.class,
            GlobalExceptionHandler.class,
            JwtProvider.class,
            AccessChecker.class,
            FeeCalculator.class,
            NagagiFeeCalculatorAdapter.class,
            NagagiPaymentIntegrationService.class,
            NagagiPersistenceService.class,
            NagagiPushService.class,
            NagagiMediaStorageService.class,
            NagagiPythonClient.class,
            NagagiSessionService.class,
            NagagiController.class
    })
    static class TestConfig {

        @Bean
        Clock clock() {
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return SEOUL;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return TestBeanHolder.clockInstantRef.get();
                }
            };
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() throws TransactionException {
                    return new Object();
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                }
            };
        }

        @Bean
        TransactionTemplate transactionTemplate(PlatformTransactionManager tm) {
            return new TransactionTemplate(tm);
        }

        @Bean
        AdminRepository adminRepository() {
            return mock(AdminRepository.class);
        }

        @Bean
        NagagiSessionRepository nagagiSessionRepository() {
            return mock(NagagiSessionRepository.class);
        }

        @Bean
        NagagiDetectionRepository nagagiDetectionRepository() {
            return mock(NagagiDetectionRepository.class);
        }

        @Bean
        NagagiFeeSnapshotRepository nagagiFeeSnapshotRepository() {
            return mock(NagagiFeeSnapshotRepository.class);
        }

        @Bean
        NagagiPushRequestRepository nagagiPushRequestRepository() {
            return mock(NagagiPushRequestRepository.class);
        }

        @Bean
        NagagiPushDeliveryRepository nagagiPushDeliveryRepository() {
            return mock(NagagiPushDeliveryRepository.class);
        }

        @Bean
        NagagiExitIdempotencyRepository nagagiExitIdempotencyRepository() {
            return mock(NagagiExitIdempotencyRepository.class);
        }

        @Bean
        NagagiDomainQueryRepository nagagiDomainQueryRepository() {
            return mock(NagagiDomainQueryRepository.class);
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
        SeatRepository seatRepository() {
            return mock(SeatRepository.class);
        }

        @Bean
        MemberRepository memberRepository() {
            return mock(MemberRepository.class);
        }

        @Bean
        PushInstallationRepository pushInstallationRepository() {
            return mock(PushInstallationRepository.class);
        }

        @Bean
        FeePolicyRepository feePolicyRepository() {
            return mock(FeePolicyRepository.class);
        }

        @Bean
        PaymentRepository paymentRepository() {
            return mock(PaymentRepository.class);
        }

        @Bean
        FirebasePushSender firebasePushSender() {
            return mock(FirebasePushSender.class);
        }

        @Bean
        NotificationService notificationService() {
            return mock(NotificationService.class);
        }
    }
}
