package com.example.chagok.admin.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookNoticeDeliveryEntity;
import com.example.chagok.admin.model.entity.WookNoticeRecipientSetEntity;
import com.example.chagok.admin.model.entity.WookNoticeSendJobEntity;
import com.example.chagok.admin.model.entity.WookParkingAuditEntity;
import com.example.chagok.admin.model.entity.WookParkingIdempotencyEntity;
import com.example.chagok.admin.model.entity.WookSeatPhotoAnalysisEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookBulkNoticeRepository;
import com.example.chagok.admin.repository.WookNoticeDeliveryRepository;
import com.example.chagok.admin.repository.WookNoticeRecipientSetRepository;
import com.example.chagok.admin.repository.WookParkingAuditRepository;
import com.example.chagok.admin.repository.WookParkingIdempotencyRepository;
import com.example.chagok.admin.repository.WookParkingManagementRepository;
import com.example.chagok.admin.repository.WookSeatPhotoAnalysisRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookBulkNoticeDispatchService;
import com.example.chagok.admin.service.WookBulkNoticeService;
import com.example.chagok.admin.service.WookForceExitService;
import com.example.chagok.admin.service.WookParkingFloorService;
import com.example.chagok.admin.service.WookParkingHistoryService;
import com.example.chagok.admin.service.WookSeatPhotoAnalysisClient;
import com.example.chagok.admin.service.WookSeatPhotoReplacementService;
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
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.MemberPushInstallationService;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.notification.service.PushInstallationChangeNotifier;
import com.example.chagok.notification.sse.SseService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.service.ZoneService;
import com.example.chagok.payment.service.PaymentService;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.google.api.client.json.gson.GsonFactory;
import com.google.firebase.ErrorCode;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class WookAdminFeaturesIntegrationTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-24T07:00:00Z"); // 2026-12-24T16:00:00+09:00
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private HttpServer pythonServer;
    private volatile HttpHandler pythonHandler;
    private AnnotationConfigWebApplicationContext app;
    private MockMvc mvc;

    private String admin1Bearer;
    private String admin2Bearer;
    private String memberBearer;
    private String deletedAdminBearer;

    private BranchEntity branch1;
    private BranchEntity branch2;
    private AdminEntity admin1;
    private AdminEntity admin2;
    private FloorEntity floor1;
    private FloorEntity floor2;
    private ZoneEntity zone1;
    private ZoneEntity zone2;

    private final Map<Long, MemberEntity> memberStore = new ConcurrentHashMap<>();
    private final Map<UUID, PushInstallationEntity> installStore = new ConcurrentHashMap<>();
    private final Map<String, WookNoticeRecipientSetEntity> recipientSetStore = new ConcurrentHashMap<>();
    private final Map<String, WookNoticeSendJobEntity> sendJobStore = new ConcurrentHashMap<>();
    private final Map<Long, WookNoticeDeliveryEntity> deliveryStore = new ConcurrentHashMap<>();
    private final Map<Long, FloorEntity> floorStore = new ConcurrentHashMap<>();
    private final Map<Long, ZoneEntity> zoneStore = new ConcurrentHashMap<>();
    private final Map<Long, SeatEntity> seatStore = new ConcurrentHashMap<>();
    private final Map<Long, VehicleEntity> vehicleStore = new ConcurrentHashMap<>();
    private final Map<Long, ParkingRecordEntity> recordStore = new ConcurrentHashMap<>();
    private final Map<Long, WookZoneLayoutV2Entity> layoutStore = new ConcurrentHashMap<>();
    private final Map<String, WookSeatPhotoAnalysisEntity> analysisStore = new ConcurrentHashMap<>();
    private final Map<String, WookParkingIdempotencyEntity> idemStore = new ConcurrentHashMap<>();
    private final Map<Long, WookParkingAuditEntity> auditStore = new ConcurrentHashMap<>();

    private final AtomicLong deliverySeq = new AtomicLong(1);
    private final AtomicLong floorSeq = new AtomicLong(100);
    private final AtomicLong seatSeq = new AtomicLong(500);
    private final AtomicLong auditSeq = new AtomicLong(1);
    private final AtomicBoolean firebaseAvailable = new AtomicBoolean(true);

    @BeforeAll
    void startEnvironment() throws IOException {
        pythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pythonServer.setExecutor(Executors.newCachedThreadPool());
        pythonServer.createContext("/admin/wook-seat-photo/analyze", exchange -> {
            try (exchange) {
                pythonHandler.handle(exchange);
            }
        });
        pythonServer.start();

        app = new AnnotationConfigWebApplicationContext();
        app.setServletContext(new MockServletContext());
        app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("wook-admin-test", Map.of(
                "jwt.secret", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "jwt.expiration-ms", "300000",
                "app.plate-api.base-url", "http://127.0.0.1:" + pythonServer.getAddress().getPort(),
                "app.wook-seat-photo.read-timeout", "PT30S",
                "app.wook-seat-photo.max-bytes", "1024",
                "app.wook-notices.worker-threads", "2",
                "app.wook-notices.batch-size", "10")));
        app.register(TestAppConfig.class);
        app.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();

        JwtProvider jwt = app.getBean(JwtProvider.class);
        admin1Bearer = "Bearer " + jwt.createToken(10L, LoginUser.ROLE_ADMIN);
        admin2Bearer = "Bearer " + jwt.createToken(20L, LoginUser.ROLE_ADMIN);
        deletedAdminBearer = "Bearer " + jwt.createToken(999L, LoginUser.ROLE_ADMIN);
        memberBearer = "Bearer " + jwt.createToken(1L, LoginUser.ROLE_MEMBER);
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
    void resetAll() {
        memberStore.clear();
        installStore.clear();
        recipientSetStore.clear();
        sendJobStore.clear();
        deliveryStore.clear();
        floorStore.clear();
        zoneStore.clear();
        seatStore.clear();
        vehicleStore.clear();
        recordStore.clear();
        layoutStore.clear();
        analysisStore.clear();
        idemStore.clear();
        auditStore.clear();
        deliverySeq.set(1);
        floorSeq.set(100);
        seatSeq.set(500);
        auditSeq.set(1);
        firebaseAvailable.set(true);

        branch1 = BranchEntity.builder().branchId(1L).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        branch2 = BranchEntity.builder().branchId(2L).branchCode("PG002").name("판교점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        admin1 = AdminEntity.builder().adminId(10L).branch(branch1).name("강남관리자").loginId("admin1").password("x").build();
        admin2 = AdminEntity.builder().adminId(20L).branch(branch2).name("판교관리자").loginId("admin2").password("x").build();

        floor1 = FloorEntity.builder().floorId(10L).branch(branch1).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        floor2 = FloorEntity.builder().floorId(20L).branch(branch2).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        floorStore.put(10L, floor1);
        floorStore.put(20L, floor2);

        zone1 = new ZoneEntity(floor1, "A", "강남 A");
        ReflectionTestUtils.setField(zone1, "zoneId", 100L);
        zone2 = new ZoneEntity(floor2, "A", "판교 A");
        ReflectionTestUtils.setField(zone2, "zoneId", 200L);
        zoneStore.put(100L, zone1);
        zoneStore.put(200L, zone2);

        wireMocks();
        pythonHandler = exchange -> exchange.sendResponseHeaders(500, -1);
    }

    @Test
    void enforcesAuthAndBranchIsolationAcrossNoticeAndParkingApis() throws Exception {
        mvc.perform(get("/api/admin/wook-notices/members")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/wook-notices/members").header(HttpHeaders.AUTHORIZATION, memberBearer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/wook-notices/members").header(HttpHeaders.AUTHORIZATION, deletedAdminBearer))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/api/admin/wook-parking/floors")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/wook-parking/floors").header(HttpHeaders.AUTHORIZATION, memberBearer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/wook-parking/floors/20/zones").header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/wook-parking/zones/200/layout").header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void handlesBulkNoticeAllFilteredExclusionPartialFailureUnregisteredProtectionIdempotencyAndFirebaseDisabled()
            throws Exception {
        MemberEntity m1 = member(1L, "user01", "김민수", MemberStatus.ACTIVE);
        MemberEntity m2 = member(2L, "user02", "이서연", MemberStatus.ACTIVE);
        MemberEntity m3 = member(3L, "user03", "박지훈", MemberStatus.ACTIVE);
        MemberEntity m4Withdrawn = member(4L, "user04", "탈퇴자", MemberStatus.WITHDRAWN);
        memberStore.putAll(Map.of(1L, m1, 2L, m2, 3L, m3, 4L, m4Withdrawn));

        UUID d1Web = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID d1Android = UUID.fromString("22222222-2222-4222-8222-222222222222");
        UUID d2TempFail = UUID.fromString("33333333-3333-4333-8333-333333333333");
        // m3 has NO devices!
        installStore.put(d1Web, inst(d1Web, 1L, "fid-web-1", Platform.WEB));
        installStore.put(d1Android, inst(d1Android, 1L, "fid-and-1", Platform.ANDROID));
        installStore.put(d2TempFail, inst(d2TempFail, 2L, "fid-and-2", Platform.ANDROID));

        // 1) EXPLICIT with empty memberIds=[] MUST return 400 (never send-all!)
        mvc.perform(post("/api/admin/wook-notices/recipient-sets")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"selectionMode\":\"EXPLICIT\",\"memberIds\":[]}"))
                .andExpect(status().isBadRequest());

        // 2) ALL_FILTERED across all pages excluding nothing (withdrawn excluded automatically)
        String rsBody = mvc.perform(post("/api/admin/wook-notices/recipient-sets")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"selectionMode\":\"ALL_FILTERED\",\"keyword\":\"\",\"excludedMemberIds\":[]}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode rsJson = jsonMapper.readTree(rsBody);
        String recipientSetId = rsJson.path("recipientSetId").asString();
        assertThat(rsJson.path("selectedMemberCount").asInt()).isEqualTo(3);
        assertThat(rsJson.path("targetDeviceCount").asInt()).isEqualTo(3);
        assertThat(rsJson.path("noDeviceMemberCount").asInt()).isEqualTo(1);
        assertThat(rsJson.path("expiresAt").asString()).endsWith("+09:00");

        // 3) Other admin CANNOT use admin1's recipientSetId -> 403
        String reqId1 = UUID.randomUUID().toString();
        mvc.perform(post("/api/admin/wook-notices/sends")
                .header(HttpHeaders.AUTHORIZATION, admin2Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recipientSetId":"%s","title":"공지","body":"내용"}
                        """.formatted(reqId1, recipientSetId)))
                .andExpect(status().isForbidden());

        // 4) Firebase disabled -> 503
        firebaseAvailable.set(false);
        mvc.perform(post("/api/admin/wook-notices/sends")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recipientSetId":"%s","title":"공지","body":"내용"}
                        """.formatted(reqId1, recipientSetId)))
                .andExpect(status().isServiceUnavailable());
        firebaseAvailable.set(true);

        // 5) Dispatch behavior:
        //    - d1Web ("fid-web-1"): ACCEPTED
        //    - d1Android ("fid-and-1"): UNREGISTERED (and owner refreshed fid mid-flight -> deleteOwnedWithFid protects new fid!)
        //    - d2TempFail ("fid-and-2"): TEMPORARY_FAILURE (device MUST NOT be deleted!)
        FirebaseMessaging firebase = app.getBean(FirebaseMessaging.class);
        when(firebase.send(any(Message.class))).thenAnswer(inv -> {
            String msgJson = GsonFactory.getDefaultInstance().toString(inv.getArgument(0));
            JsonNode msg = jsonMapper.readTree(msgJson);
            String fid = msg.path("fid").asString();
            if ("fid-web-1".equals(fid)) {
                assertThat(msg.path("data").path("type").asString()).isEqualTo("TEST");
                assertThat(msg.path("data").path("title").asString()).isEqualTo("정기 점검 안내");
                assertThat(msg.has("notification")).isFalse();
                return "msg-1";
            }
            if ("fid-and-1".equals(fid)) {
                // Simulate concurrent FID refresh while FCM call was in flight
                installStore.put(d1Android, inst(d1Android, 1L, "fid-and-1-refreshed", Platform.ANDROID));
                FirebaseMessagingException ex = mock(FirebaseMessagingException.class);
                when(ex.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
                when(ex.getErrorCode()).thenReturn(ErrorCode.NOT_FOUND);
                throw ex;
            }
            FirebaseMessagingException temp = mock(FirebaseMessagingException.class);
            when(temp.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNAVAILABLE);
            when(temp.getErrorCode()).thenReturn(ErrorCode.UNAVAILABLE);
            throw temp;
        });

        String sendBody = mvc.perform(post("/api/admin/wook-notices/sends")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recipientSetId":"%s","title":"정기 점검 안내","body":"내일 오전 점검 예정입니다."}
                        """.formatted(reqId1, recipientSetId)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String sendId = jsonMapper.readTree(sendBody).path("sendId").asString();

        // 6) Idempotency: same requestId + same body -> 202 same sendId; same requestId + different body -> 409!
        String replayBody = mvc.perform(post("/api/admin/wook-notices/sends")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recipientSetId":"%s","title":"정기 점검 안내","body":"내일 오전 점검 예정입니다."}
                        """.formatted(reqId1, recipientSetId)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(replayBody).path("sendId").asString()).isEqualTo(sendId);

        mvc.perform(post("/api/admin/wook-notices/sends")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recipientSetId":"%s","title":"다른 제목","body":"다른 내용"}
                        """.formatted(reqId1, recipientSetId)))
                .andExpect(status().isConflict());

        // Wait for async dispatch completion
        JsonNode statusJson = waitUntilNoticeDone(sendId);
        assertThat(statusJson.path("state").asString()).isEqualTo("COMPLETED");
        assertThat(statusJson.path("targetDeviceCount").asInt()).isEqualTo(3);
        assertThat(statusJson.path("acceptedDeviceCount").asInt()).isEqualTo(1);
        assertThat(statusJson.path("failedDeviceCount").asInt()).isEqualTo(2);
        assertThat(statusJson.path("skippedDeviceCount").asInt()).isEqualTo(0);
        assertThat(statusJson.path("unknownDeviceCount").asInt()).isEqualTo(0);
        assertThat(statusJson.path("noDeviceMemberCount").asInt()).isEqualTo(1);
        // Never leak FID
        assertThat(statusJson.toString()).doesNotContain("fid-web-1", "fid-and-1", "fid-and-2");

        // Member 1 has 1 ACCEPTED + 1 FAILED -> PARTIAL; Member 2 -> FAILED; Member 3 -> NO_DEVICE
        assertThat(statusJson.path("memberResults").get(0).path("summaryStatus").asString()).isEqualTo("PARTIAL");
        assertThat(statusJson.path("memberResults").get(1).path("summaryStatus").asString()).isEqualTo("FAILED");
        assertThat(statusJson.path("memberResults").get(2).path("summaryStatus").asString()).isEqualTo("NO_DEVICE");

        // Refreshed FID was preserved by deleteOwnedWithFid, and temporary-failure device was NOT deleted!
        assertThat(installStore.get(d1Android).getFid()).isEqualTo("fid-and-1-refreshed");
        assertThat(installStore).containsKey(d2TempFail);
        PushInstallationRepository pushRepo = app.getBean(PushInstallationRepository.class);
        verify(pushRepo).deleteOwnedWithFid(d1Android, 1L, "fid-and-1");
        verify(pushRepo, never()).deleteOwnedWithFid(d2TempFail, 2L, "fid-and-2");

        // Other admin cannot view send status -> 403
        mvc.perform(get("/api/admin/wook-notices/sends/" + sendId)
                .header(HttpHeaders.AUTHORIZATION, admin2Bearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void paginatesMembersByTenFiltersByDeviceRegistrationAndPlatformAvoidsDuplicatesAndMatchesAllFiltered()
            throws Exception {
        // Seed 15 active members + 2 withdrawn members
        // 1..4: ANDROID only (member 1 has 2 ANDROID devices to test no duplicate rows!)
        // 5..7: WEB only
        // 8..10: BOTH ANDROID + WEB (2 devices each -> must appear ONCE with installationCount=2!)
        // 11..15: UNREGISTERED (0 devices)
        // 16..17: WITHDRAWN (even with device, must be excluded!)
        for (long id = 1; id <= 15; id++) {
            String prefix = (id <= 10) ? "kim" : "park";
            memberStore.put(id, member(id, prefix + String.format("%02d", id), "회원" + id, MemberStatus.ACTIVE));
        }
        memberStore.put(16L, member(16L, "kim16", "탈퇴16", MemberStatus.WITHDRAWN));
        memberStore.put(17L, member(17L, "park17", "탈퇴17", MemberStatus.WITHDRAWN));

        for (long id = 1; id <= 4; id++) {
            UUID u = UUID.randomUUID();
            installStore.put(u, inst(u, id, "fid-and-" + id, Platform.ANDROID));
        }
        UUID extraAnd = UUID.randomUUID();
        installStore.put(extraAnd, inst(extraAnd, 1L, "fid-and-1b", Platform.ANDROID));

        for (long id = 5; id <= 7; id++) {
            UUID u = UUID.randomUUID();
            installStore.put(u, inst(u, id, "fid-web-" + id, Platform.WEB));
        }
        for (long id = 8; id <= 10; id++) {
            UUID ua = UUID.randomUUID();
            UUID uw = UUID.randomUUID();
            installStore.put(ua, inst(ua, id, "fid-both-and-" + id, Platform.ANDROID));
            installStore.put(uw, inst(uw, id, "fid-both-web-" + id, Platform.WEB));
        }
        UUID withdrawnInst = UUID.randomUUID();
        installStore.put(withdrawnInst, inst(withdrawnInst, 16L, "fid-withdrawn", Platform.ANDROID));

        // 1) Default size=10 pagination, totalElements=15, totalPages=2, no duplicate rows, accurate counts
        JsonNode page0 = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(page0.path("page").asInt()).isEqualTo(0);
        assertThat(page0.path("number").asInt()).isEqualTo(0);
        assertThat(page0.path("size").asInt()).isEqualTo(10);
        assertThat(page0.path("totalElements").asLong()).isEqualTo(15L);
        assertThat(page0.path("totalPages").asInt()).isEqualTo(2);
        assertThat(page0.path("first").asBoolean()).isTrue();
        assertThat(page0.path("last").asBoolean()).isFalse();
        assertThat(page0.path("items")).hasSize(10);
        assertThat(page0.path("content")).isEqualTo(page0.path("items"));
        assertThat(page0.path("items").get(0).path("memberId").asLong()).isEqualTo(1L);
        assertThat(page0.path("items").get(0).path("installationCount").asLong()).isEqualTo(2L);
        assertThat(page0.path("items").get(7).path("memberId").asLong()).isEqualTo(8L);
        assertThat(page0.path("items").get(7).path("installationCount").asLong()).isEqualTo(2L);

        JsonNode page1 = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?page=1")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(page1.path("page").asInt()).isEqualTo(1);
        assertThat(page1.path("number").asInt()).isEqualTo(1);
        assertThat(page1.path("size").asInt()).isEqualTo(10);
        assertThat(page1.path("items")).hasSize(5);
        assertThat(page1.path("content")).isEqualTo(page1.path("items"));
        assertThat(page1.path("totalElements").asLong()).isEqualTo(15L);
        assertThat(page1.path("totalPages").asInt()).isEqualTo(2);
        assertThat(page1.path("first").asBoolean()).isFalse();
        assertThat(page1.path("last").asBoolean()).isTrue();
        assertThat(page1.path("items").get(0).path("memberId").asLong()).isEqualTo(11L);
        assertThat(page1.path("items").get(0).path("installationCount").asLong()).isEqualTo(0L);

        // Out-of-range page (exceeds totalPages) -> consistent empty page response
        JsonNode outOfRange = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?page=5&size=10")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(outOfRange.path("content")).isEmpty();
        assertThat(outOfRange.path("items")).isEmpty();
        assertThat(outOfRange.path("number").asInt()).isEqualTo(5);
        assertThat(outOfRange.path("size").asInt()).isEqualTo(10);
        assertThat(outOfRange.path("totalElements").asLong()).isEqualTo(15L);
        assertThat(outOfRange.path("totalPages").asInt()).isEqualTo(2);
        assertThat(outOfRange.path("first").asBoolean()).isFalse();
        assertThat(outOfRange.path("last").asBoolean()).isTrue();

        // Empty search result -> consistent 0-total page response
        JsonNode emptySearch = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?keyword=no-such-user")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(emptySearch.path("content")).isEmpty();
        assertThat(emptySearch.path("items")).isEmpty();
        assertThat(emptySearch.path("number").asInt()).isEqualTo(0);
        assertThat(emptySearch.path("size").asInt()).isEqualTo(10);
        assertThat(emptySearch.path("totalElements").asLong()).isEqualTo(0L);
        assertThat(emptySearch.path("totalPages").asInt()).isEqualTo(0);
        assertThat(emptySearch.path("first").asBoolean()).isTrue();
        assertThat(emptySearch.path("last").asBoolean()).isTrue();

        // Multi-page navigation (3 pages with size=5 on filtered keyword="kim": 10 members -> 2 pages; all 15 -> 3 pages)
        JsonNode midPage = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?page=1&size=5")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(midPage.path("number").asInt()).isEqualTo(1);
        assertThat(midPage.path("size").asInt()).isEqualTo(5);
        assertThat(midPage.path("totalElements").asLong()).isEqualTo(15L);
        assertThat(midPage.path("totalPages").asInt()).isEqualTo(3);
        assertThat(midPage.path("first").asBoolean()).isFalse();
        assertThat(midPage.path("last").asBoolean()).isFalse();
        assertThat(midPage.path("content")).hasSize(5);
        assertThat(midPage.path("content").get(0).path("memberId").asLong()).isEqualTo(6L);
        assertThat(midPage.path("content").get(4).path("memberId").asLong()).isEqualTo(10L);

        // Filtered search pagination (keyword="kim" matches 10 active members -> 2 pages at size=6)
        JsonNode filteredPage0 = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?keyword=kim&page=0&size=6")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(filteredPage0.path("totalElements").asLong()).isEqualTo(10L);
        assertThat(filteredPage0.path("totalPages").asInt()).isEqualTo(2);
        assertThat(filteredPage0.path("first").asBoolean()).isTrue();
        assertThat(filteredPage0.path("last").asBoolean()).isFalse();
        assertThat(filteredPage0.path("content")).hasSize(6);

        JsonNode filteredPage1 = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?keyword=kim&page=1&size=6")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(filteredPage1.path("totalElements").asLong()).isEqualTo(10L);
        assertThat(filteredPage1.path("totalPages").asInt()).isEqualTo(2);
        assertThat(filteredPage1.path("first").asBoolean()).isFalse();
        assertThat(filteredPage1.path("last").asBoolean()).isTrue();
        assertThat(filteredPage1.path("content")).hasSize(4);

        // 2) REGISTERED filter -> 10 members (1..10)
        JsonNode reg = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?deviceRegistration=REGISTERED")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(reg.path("totalElements").asLong()).isEqualTo(10L);
        assertThat(reg.path("items")).hasSize(10);

        // 3) UNREGISTERED filter -> 5 members (11..15)
        JsonNode unreg = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?deviceRegistration=UNREGISTERED")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(unreg.path("totalElements").asLong()).isEqualTo(5L);
        assertThat(unreg.path("items")).hasSize(5);

        // 4) platform=ANDROID -> 7 members (1..4 + 8..10), no duplicates!
        JsonNode android = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?platform=ANDROID")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(android.path("totalElements").asLong()).isEqualTo(7L);
        assertThat(android.path("items")).hasSize(7);

        // 5) platform=WEB -> 6 members (5..7 + 8..10)
        JsonNode web = jsonMapper.readTree(mvc.perform(get("/api/admin/wook-notices/members?platform=WEB")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(web.path("totalElements").asLong()).isEqualTo(6L);

        // 6) Validation errors -> 400
        mvc.perform(get("/api/admin/wook-notices/members?deviceRegistration=UNREGISTERED&platform=ANDROID")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?deviceRegistration=UNREGISTERED&platform=WEB")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?deviceRegistration=UNKNOWN")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?platform=IOS")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?page=-1")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?page=abc")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?size=0")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?size=-5")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/wook-notices/members?size=101")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isBadRequest());

        // 7) ALL_FILTERED recipient-set uses EXACT same filter across all pages minus excludedMemberIds,
        //    AND sends to ALL valid registered devices of confirmed members (even WEB devices of ANDROID-matched members!)
        //    Filter: keyword="kim", deviceRegistration="REGISTERED", platform="ANDROID", excluded=[2]
        //    Matching members: 1, 2, 3, 4, 8, 9, 10 -> minus [2] => 6 members: 1(2d), 3(1d), 4(1d), 8(2d), 9(2d), 10(2d) = 10 devices!
        String rsFilteredBody = mvc.perform(post("/api/admin/wook-notices/recipient-sets")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "selectionMode": "ALL_FILTERED",
                          "memberIds": [],
                          "keyword": "kim",
                          "deviceRegistration": "REGISTERED",
                          "platform": "ANDROID",
                          "excludedMemberIds": [2]
                        }
                        """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode rsFiltered = jsonMapper.readTree(rsFilteredBody);
        assertThat(rsFiltered.path("selectedMemberCount").asInt()).isEqualTo(6);
        assertThat(rsFiltered.path("targetDeviceCount").asInt()).isEqualTo(10);
        assertThat(rsFiltered.path("noDeviceMemberCount").asInt()).isEqualTo(0);

        // Contradictory filter on recipient-sets -> 400
        mvc.perform(post("/api/admin/wook-notices/recipient-sets")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "selectionMode": "ALL_FILTERED",
                          "keyword": "",
                          "deviceRegistration": "UNREGISTERED",
                          "platform": "WEB",
                          "excludedMemberIds": []
                        }
                        """))
                .andExpect(status().isBadRequest());
    }

    @Test
    @Timeout(60)
    void handlesPhotoAnalysisResponseInversionOccupiedRemovalConflictAndReplacement() throws Exception {
        SeatEntity s1 = seat(501L, zone1, "A-01", OccupancyStatus.EMPTY, true);
        SeatEntity s2Occupied = seat(502L, zone1, "A-02", OccupancyStatus.OCCUPIED, true);
        seatStore.put(501L, s1);
        seatStore.put(502L, s2Occupied);
        // Mirror a DB sequence: newly allocated IDs must not overwrite the existing fixtures.
        seatSeq.set(502L);

        // Unsupported file type -> 415; oversized file -> 413
        mvc.perform(multipart("/api/admin/wook-parking/zones/100/photo-analyses")
                .file(new MockMultipartFile("file", "bad.txt", "text/plain", "hello".getBytes(UTF_8)))
                .param("requestId", UUID.randomUUID().toString())
                .param("expectedRevision", "0")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isUnsupportedMediaType());

        mvc.perform(multipart("/api/admin/wook-parking/zones/100/photo-analyses")
                .file(new MockMultipartFile("file", "big.jpg", "image/jpeg", new byte[2048]))
                .param("requestId", UUID.randomUUID().toString())
                .param("expectedRevision", "0")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                .andExpect(status().isPayloadTooLarge());

        // Response-order inversion: slow request A starts BEFORE fast request B, finishes AFTER B!
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        AtomicLong callCounter = new AtomicLong(0);

        pythonHandler = exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
            String analysisId = extractPart(reqBody, "analysis_id");
            long idx = callCounter.incrementAndGet();
            if (idx == 1) {
                slowStarted.countDown();
                try {
                    releaseSlow.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }
            String json = """
                    {
                      "analysis_id": "%s",
                      "zone_id": 100,
                      "zone_name": "A",
                      "image_size": {"width": 1000, "height": 500},
                      "total_bays": 2,
                      "seats": [
                        {"detected_id":"d-1","seat_no":"A-01","row":"left","polygon":[[10,10],[100,10],[100,100],[10,100]],"occupancy_status":"UNKNOWN","confidence":0.93},
                        {"detected_id":"d-2","seat_no":"A-03","row":"right","polygon":[[200,10],[300,10],[300,100],[200,100]],"occupancy_status":"UNKNOWN","confidence":0.0}
                      ],
                      "warnings": []
                    }
                    """.formatted(analysisId);
            byte[] out = json.getBytes(UTF_8);
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
        };

        var pool = Executors.newSingleThreadExecutor();
        Future<String> slowFuture;
        try {
            slowFuture = pool.submit(() -> mvc.perform(multipart("/api/admin/wook-parking/zones/100/photo-analyses")
                    .file(new MockMultipartFile("file", "old.jpg", "image/jpeg", "img-old".getBytes(UTF_8)))
                    .param("requestId", UUID.randomUUID().toString())
                    .param("expectedRevision", "0")
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());

            assertThat(slowStarted.await(30, TimeUnit.SECONDS)).isTrue();

            // Fast request B starts and finishes first!
            String fastBody = mvc.perform(multipart("/api/admin/wook-parking/zones/100/photo-analyses")
                    .file(new MockMultipartFile("file", "new.jpg", "image/jpeg", "img-new".getBytes(UTF_8)))
                    .param("requestId", UUID.randomUUID().toString())
                    .param("expectedRevision", "0")
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            JsonNode fastJson = jsonMapper.readTree(fastBody);
            assertThat(fastJson.path("seats").get(0).path("confidence").asDouble()).isEqualTo(0.93);
            assertThat(fastJson.path("seats").get(1).path("confidence").asDouble()).isZero();
            assertThat(fastJson.path("seats").get(1).path("confidence").isNumber()).isTrue();
            assertThat(fastJson.path("isLatest").asBoolean()).isTrue();
            assertThat(fastJson.path("mappingRequiresReview").asBoolean()).isTrue();
            assertThat(fastJson.path("conflicts")).hasSize(1);
            assertThat(fastJson.path("conflicts").get(0).path("seatId").asLong()).isEqualTo(502L);

            releaseSlow.countDown();
            JsonNode slowJson = jsonMapper.readTree(slowFuture.get(30, TimeUnit.SECONDS));
            assertThat(slowJson.path("isLatest").asBoolean()).isFalse();

            // Attempting to apply STALE analysis A -> 409 STALE_ANALYSIS!
            mvc.perform(put("/api/admin/wook-parking/zones/100/layout")
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {
                              "requestId":"%s",
                              "analysisId":"%s",
                              "expectedRevision":0,
                              "mappings":[{"detectedId":"d-1","existingSeatId":501},{"detectedId":"d-2","existingSeatId":null}]
                            }
                            """.formatted(UUID.randomUUID(), slowJson.path("analysisId").asString())))
                    .andExpect(status().isConflict());

            // Attempting to apply LATEST analysis B while s2Occupied (502) is excluded -> 409 with details.conflicts!
            String conflictBody = mvc.perform(put("/api/admin/wook-parking/zones/100/layout")
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {
                              "requestId":"%s",
                              "analysisId":"%s",
                              "expectedRevision":0,
                              "mappings":[{"detectedId":"d-1","existingSeatId":501},{"detectedId":"d-2","existingSeatId":null}]
                            }
                            """.formatted(UUID.randomUUID(), fastJson.path("analysisId").asString())))
                    .andExpect(status().isConflict())
                    .andReturn().getResponse().getContentAsString();
            assertThat(jsonMapper.readTree(conflictBody).path("details").path("conflicts").get(0).path("seatId").asLong())
                    .isEqualTo(502L);

            // Once s2Occupied is vacated (EMPTY), applying analysis B succeeds, retires 502, adds A-03(EMPTY), saves WookZoneLayoutV2Entity rev=1!
            s2Occupied.updateOccupancy(OccupancyStatus.EMPTY, null);
            String replacedBody = mvc.perform(put("/api/admin/wook-parking/zones/100/layout")
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {
                              "requestId":"%s",
                              "analysisId":"%s",
                              "expectedRevision":0,
                              "mappings":[{"detectedId":"d-1","existingSeatId":501},{"detectedId":"d-2","existingSeatId":null}]
                            }
                            """.formatted(UUID.randomUUID(), fastJson.path("analysisId").asString())))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            JsonNode replaced = jsonMapper.readTree(replacedBody);
            assertThat(replaced.path("revision").asLong()).isEqualTo(1L);
            assertThat(replaced.path("addedCount").asInt()).isEqualTo(1);
            assertThat(replaced.path("retainedCount").asInt()).isEqualTo(1);
            assertThat(replaced.path("retiredCount").asInt()).isEqualTo(1);
            assertThat(s2Occupied.isRetired()).isTrue();
            assertThat(s2Occupied.isActive()).isTrue(); // retired != manually disabled!
            assertThat(layoutStore.get(100L).getRevision()).isEqualTo(1L);
            JsonNode storedSeats = jsonMapper.readTree(layoutStore.get(100L).getSeatsJson());
            assertThat(storedSeats.get(0).path("confidence").asDouble()).isEqualTo(0.93);
            assertThat(storedSeats.get(0).path("polygon").get(0).get(0).asDouble()).isEqualTo(0.01);
            String savedBody = mvc.perform(get("/api/admin/wook-parking/zones/100/layout")
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            JsonNode savedSeats = jsonMapper.readTree(savedBody).path("seats");
            assertThat(savedSeats.get(0).path("confidence").asDouble()).as(savedBody).isEqualTo(0.93);
            assertThat(savedSeats.get(1).path("confidence").asDouble()).isZero();
            assertThat(savedSeats.get(1).path("confidence").isNumber()).isTrue();
            assertThat(savedSeats.get(1).path("occupancyStatus").asString()).isEqualTo("EMPTY");
            assertThat(savedSeats.get(0).path("polygon").get(0).get(0).asDouble()).isEqualTo(10.0);
        } finally {
            releaseSlow.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void createsB6FloorHandlesDuplicateConflictAndExecutesForceExitWithSingleTimestampAndInconsistencyProtection()
            throws Exception {
        // 1) Create B6 (-6) floor without arbitrary B5 limit
        String floorReqId = UUID.randomUUID().toString();
        String floorBody = mvc.perform(post("/api/admin/wook-parking/floors")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","floorName":"B6","floorOrder":-6,"floorType":"NORMAL","description":"지하 6층"}
                        """.formatted(floorReqId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(floorBody).path("floorName").asString()).isEqualTo("B6");
        assertThat(jsonMapper.readTree(floorBody).path("floorOrder").asInt()).isEqualTo(-6);

        // Duplicate floor name with new requestId -> 409
        mvc.perform(post("/api/admin/wook-parking/floors")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","floorName":"B6","floorOrder":-6,"floorType":"NORMAL"}
                        """.formatted(UUID.randomUUID())))
                .andExpect(status().isConflict());

        // 2) Force exit with fixed clock: preserves seat.lastDetectedAt and seat.active=false!
        LocalDateTime cameraDetectedAt = LocalDateTime.of(2026, 12, 24, 13, 0);
        SeatEntity targetSeat = seat(601L, zone1, "A-01", OccupancyStatus.OCCUPIED, false);
        targetSeat.updateOccupancy(OccupancyStatus.OCCUPIED, cameraDetectedAt);
        seatStore.put(601L, targetSeat);

        VehicleEntity car = new VehicleEntity("12가3456", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(car, "vehicleId", 701L);
        ReflectionTestUtils.setField(car, "seat", targetSeat);
        vehicleStore.put(701L, car);

        ParkingRecordEntity openRecord = ParkingRecordEntity.builder()
                .recordId(801L).branch(branch1).seat(targetSeat).vehicle(car)
                .entryTime(LocalDateTime.of(2026, 12, 24, 13, 0)).exitTime(null).status(RecordStatus.PARKED).build();
        recordStore.put(801L, openRecord);

        // Mismatched recordId (simulating concurrent new parking) -> 409 RECORD_MISMATCH
        mvc.perform(post("/api/admin/wook-parking/seats/601/force-exit")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recordId":999,"reason":"오래된 요청"}
                        """.formatted(UUID.randomUUID())))
                .andExpect(status().isConflict());

        // Valid force exit
        String forceReqId = UUID.randomUUID().toString();
        String forceBody = mvc.perform(post("/api/admin/wook-parking/seats/601/force-exit")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recordId":801,"reason":"현장 확인 출차 완료"}
                        """.formatted(forceReqId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode forceJson = jsonMapper.readTree(forceBody);
        assertThat(forceJson.path("status").asString()).isEqualTo("EXITED");
        assertThat(forceJson.path("seatOccupancyStatus").asString()).isEqualTo("EMPTY");
        assertThat(forceJson.path("exitTime").asString()).isEqualTo("2026-12-24T16:00:00+09:00");
        assertThat(openRecord.getSeat().getSeatId()).isEqualTo(601L); // historical seat preserved!
        assertThat(targetSeat.getLastDetectedAt()).isEqualTo(cameraDetectedAt); // camera timestamp untouched!
        assertThat(targetSeat.isActive()).isFalse(); // manual disable untouched!
        assertThat(car.getSeat()).isNull(); // vehicle.seat_id cleared!
        assertThat(auditStore).hasSize(1);
        assertThat(auditStore.values().iterator().next().getProcessedAt())
                .isEqualTo(LocalDateTime.of(2026, 12, 24, 16, 0));

        // Same requestId replay -> 200 same auditId, NO duplicate audit!
        String replayForce = mvc.perform(post("/api/admin/wook-parking/seats/601/force-exit")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recordId":801,"reason":"현장 확인 출차 완료"}
                        """.formatted(forceReqId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(replayForce).path("auditId").asLong())
                .isEqualTo(forceJson.path("auditId").asLong());
        assertThat(auditStore).hasSize(1);

        // New requestId on already exited record -> 409 RECORD_ALREADY_EXITED!
        mvc.perform(post("/api/admin/wook-parking/seats/601/force-exit")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recordId":801,"reason":"중복 시도"}
                        """.formatted(UUID.randomUUID())))
                .andExpect(status().isConflict());

        // OCCUPIED seat with NO open record -> 409 DATA_INCONSISTENT!
        SeatEntity inconsistent = seat(602L, zone1, "A-02", OccupancyStatus.OCCUPIED, true);
        seatStore.put(602L, inconsistent);
        String incBody = mvc.perform(post("/api/admin/wook-parking/seats/602/force-exit")
                .header(HttpHeaders.AUTHORIZATION, admin1Bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","recordId":999,"reason":"불일치 확인"}
                        """.formatted(UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(incBody).path("code").asString()).isEqualTo("DATA_INCONSISTENT");
    }

    private JsonNode waitUntilNoticeDone(String sendId) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            String body = mvc.perform(get("/api/admin/wook-notices/sends/" + sendId)
                    .header(HttpHeaders.AUTHORIZATION, admin1Bearer))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            last = jsonMapper.readTree(body);
            if ("COMPLETED".equals(last.path("state").asString())) {
                return last;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Notice job did not complete in time: " + last);
    }

    private void wireMocks() {
        AdminRepository adminRepo = app.getBean(AdminRepository.class);
        MemberRepository memberRepo = app.getBean(MemberRepository.class);
        PushInstallationRepository pushRepo = app.getBean(PushInstallationRepository.class);
        WookBulkNoticeRepository noticeRepo = app.getBean(WookBulkNoticeRepository.class);
        WookNoticeRecipientSetRepository rsRepo = app.getBean(WookNoticeRecipientSetRepository.class);
        WookNoticeDeliveryRepository deliveryRepo = app.getBean(WookNoticeDeliveryRepository.class);
        FloorRepository floorRepo = app.getBean(FloorRepository.class);
        ZoneRepository zoneRepo = app.getBean(ZoneRepository.class);
        SeatRepository seatRepo = app.getBean(SeatRepository.class);
        ParkingRecordRepository recordRepo = app.getBean(ParkingRecordRepository.class);
        WookZoneLayoutV2Repository layoutRepo = app.getBean(WookZoneLayoutV2Repository.class);
        WookSeatPhotoAnalysisRepository analysisRepo = app.getBean(WookSeatPhotoAnalysisRepository.class);
        WookParkingManagementRepository mgmtRepo = app.getBean(WookParkingManagementRepository.class);
        WookParkingIdempotencyRepository idemRepo = app.getBean(WookParkingIdempotencyRepository.class);
        WookParkingAuditRepository auditRepo = app.getBean(WookParkingAuditRepository.class);
        FirebasePushSender firebasePushSender = app.getBean(FirebasePushSender.class);
        FirebaseMessaging firebaseMessaging = app.getBean(FirebaseMessaging.class);
        PaymentService paymentService = app.getBean(PaymentService.class);
        NotificationService notificationService = app.getBean(NotificationService.class);

        reset(adminRepo, memberRepo, pushRepo, noticeRepo, rsRepo, deliveryRepo,
                floorRepo, zoneRepo, seatRepo, recordRepo, layoutRepo, analysisRepo,
                mgmtRepo, idemRepo, auditRepo, firebaseMessaging, paymentService, notificationService);

        when(adminRepo.findById(10L)).thenReturn(Optional.of(admin1));
        when(adminRepo.findById(20L)).thenReturn(Optional.of(admin2));
        when(adminRepo.findById(999L)).thenReturn(Optional.empty());

        when(memberRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(memberStore.get(inv.getArgument(0))));
        when(pushRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(installStore.get(inv.getArgument(0))));
        doAnswer(inv -> {
            UUID id = inv.getArgument(0);
            Long mid = inv.getArgument(1);
            String fid = inv.getArgument(2);
            PushInstallationEntity cur = installStore.get(id);
            if (cur != null && cur.getMemberId().equals(mid) && cur.getFid().equals(fid)) {
                installStore.remove(id);
            }
            return null;
        }).when(pushRepo).deleteOwnedWithFid(any(UUID.class), anyLong(), anyString());

        // Bulk notice repos
        when(noticeRepo.findAllSelectableMembers(MemberStatus.WITHDRAWN)).thenAnswer(inv ->
                memberStore.values().stream()
                        .filter(m -> m.getStatus() != MemberStatus.WITHDRAWN)
                        .sorted((a, b) -> Long.compare(a.getMemberId(), b.getMemberId()))
                        .toList());
        when(noticeRepo.findSelectableMembersPage(any(), any(Pageable.class))).thenAnswer(inv -> {
            List<MemberEntity> list = memberStore.values().stream()
                    .filter(m -> m.getStatus() != MemberStatus.WITHDRAWN)
                    .sorted((a, b) -> Long.compare(a.getMemberId(), b.getMemberId()))
                    .toList();
            return new PageImpl<>(list, inv.getArgument(1), list.size());
        });
        when(noticeRepo.findFilteredSelectableMembersPage(
                any(MemberStatus.class), anyBoolean(), anyString(), anyString(),
                anyBoolean(), any(Platform.class), any(Pageable.class)))
                .thenAnswer(inv -> {
                    List<MemberEntity> filtered = filterMembersInMemory(
                            inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                            inv.getArgument(3), inv.getArgument(4), inv.getArgument(5));
                    Pageable pageable = inv.getArgument(6);
                    int start = Math.min((int) pageable.getOffset(), filtered.size());
                    int end = Math.min(start + pageable.getPageSize(), filtered.size());
                    return new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
                });
        when(noticeRepo.findAllFilteredSelectableMembers(
                any(MemberStatus.class), anyBoolean(), anyString(), anyString(),
                anyBoolean(), any(Platform.class)))
                .thenAnswer(inv -> filterMembersInMemory(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                        inv.getArgument(3), inv.getArgument(4), inv.getArgument(5)));
        when(noticeRepo.countInstallationsByMemberIds(anyList())).thenAnswer(inv -> {
            List<Long> ids = inv.getArgument(0);
            Map<Long, Long> counts = new HashMap<>();
            for (PushInstallationEntity inst : installStore.values()) {
                if (ids.contains(inst.getMemberId())) {
                    counts.merge(inst.getMemberId(), 1L, Long::sum);
                }
            }
            List<Object[]> rows = new ArrayList<>();
            counts.forEach((mid, cnt) -> rows.add(new Object[]{mid, cnt}));
            return rows;
        });
        when(noticeRepo.findAllInstallationsByMemberIds(anyList())).thenAnswer(inv -> {
            List<Long> ids = inv.getArgument(0);
            return installStore.values().stream()
                    .filter(i -> ids.contains(i.getMemberId()))
                    .sorted((a, b) -> a.getInstallationId().compareTo(b.getInstallationId()))
                    .toList();
        });
        when(noticeRepo.findByAdminIdAndRequestId(anyLong(), anyString())).thenAnswer(inv -> {
            Long aid = inv.getArgument(0);
            String rid = inv.getArgument(1);
            return sendJobStore.values().stream()
                    .filter(j -> j.getAdminId().equals(aid) && j.getRequestId().equals(rid))
                    .findFirst();
        });
        when(noticeRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(sendJobStore.get(inv.getArgument(0))));
        when(noticeRepo.saveAndFlush(any(WookNoticeSendJobEntity.class))).thenAnswer(inv -> {
            WookNoticeSendJobEntity j = inv.getArgument(0);
            sendJobStore.put(j.getSendId(), j);
            return j;
        });

        when(rsRepo.saveAndFlush(any(WookNoticeRecipientSetEntity.class))).thenAnswer(inv -> {
            WookNoticeRecipientSetEntity r = inv.getArgument(0);
            recipientSetStore.put(r.getRecipientSetId(), r);
            return r;
        });
        when(rsRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(recipientSetStore.get(inv.getArgument(0))));

        when(deliveryRepo.saveAllAndFlush(any())).thenAnswer(inv -> {
            List<WookNoticeDeliveryEntity> saved = new ArrayList<>();
            for (WookNoticeDeliveryEntity d : (Iterable<WookNoticeDeliveryEntity>) inv.getArgument(0)) {
                if (d.getDeliveryId() == null) {
                    ReflectionTestUtils.setField(d, "deliveryId", deliverySeq.getAndIncrement());
                }
                deliveryStore.put(d.getDeliveryId(), d);
                saved.add(d);
            }
            return saved;
        });
        when(deliveryRepo.saveAndFlush(any(WookNoticeDeliveryEntity.class))).thenAnswer(inv -> {
            WookNoticeDeliveryEntity d = inv.getArgument(0);
            deliveryStore.put(d.getDeliveryId(), d);
            return d;
        });
        when(deliveryRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(deliveryStore.get(inv.getArgument(0))));
        when(deliveryRepo.findAllBySendIdOrderByDeliveryIdAsc(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            return deliveryStore.values().stream()
                    .filter(d -> d.getSendId().equals(sid))
                    .sorted((a, b) -> Long.compare(a.getDeliveryId(), b.getDeliveryId()))
                    .toList();
        });
        when(deliveryRepo.findAllBySendIdAndMemberIdInOrderByDeliveryIdAsc(anyString(), anyList())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            List<Long> mids = inv.getArgument(1);
            return deliveryStore.values().stream()
                    .filter(d -> d.getSendId().equals(sid) && mids.contains(d.getMemberId()))
                    .sorted((a, b) -> Long.compare(a.getDeliveryId(), b.getDeliveryId()))
                    .toList();
        });

        // Floor / Zone / Seat / Layout / Analysis / Audit / Idempotency
        when(floorRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(floorStore.get(inv.getArgument(0))));
        when(floorRepo.findAllByBranch_BranchIdOrderByFloorOrderAsc(anyLong())).thenAnswer(inv -> {
            long bid = inv.getArgument(0);
            return floorStore.values().stream().filter(f -> f.getBranch().getBranchId().equals(bid)).toList();
        });
        when(floorRepo.existsByBranch_BranchIdAndFloorName(anyLong(), anyString())).thenAnswer(inv -> {
            long bid = inv.getArgument(0);
            String name = inv.getArgument(1);
            return floorStore.values().stream()
                    .anyMatch(f -> f.getBranch().getBranchId().equals(bid) && f.getFloorName().equals(name));
        });
        when(floorRepo.saveAndFlush(any(FloorEntity.class))).thenAnswer(inv -> {
            FloorEntity f = inv.getArgument(0);
            if (f.getFloorId() == null) {
                ReflectionTestUtils.setField(f, "floorId", floorSeq.incrementAndGet());
            }
            floorStore.put(f.getFloorId(), f);
            return f;
        });

        when(zoneRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(zoneStore.get(inv.getArgument(0))));
        when(zoneRepo.findAllByFloor_FloorId(anyLong())).thenAnswer(inv -> {
            long fid = inv.getArgument(0);
            return zoneStore.values().stream().filter(z -> z.getFloor().getFloorId().equals(fid)).toList();
        });

        when(seatRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(seatStore.get(inv.getArgument(0))));
        when(seatRepo.findAllByZone_ZoneId(anyLong())).thenAnswer(inv -> {
            long zid = inv.getArgument(0);
            return seatStore.values().stream()
                    .filter(s -> s.getZone().getZoneId().equals(zid) && !s.isRetired())
                    .toList();
        });
        when(seatRepo.saveAndFlush(any(SeatEntity.class))).thenAnswer(inv -> {
            SeatEntity s = inv.getArgument(0);
            if (s.getSeatId() == null) {
                ReflectionTestUtils.setField(s, "seatId", seatSeq.incrementAndGet());
            }
            seatStore.put(s.getSeatId(), s);
            return s;
        });
        when(seatRepo.saveAllAndFlush(any())).thenAnswer(inv -> {
            List<SeatEntity> out = new ArrayList<>();
            for (SeatEntity s : (Iterable<SeatEntity>) inv.getArgument(0)) {
                if (s.getSeatId() == null) {
                    ReflectionTestUtils.setField(s, "seatId", seatSeq.incrementAndGet());
                }
                seatStore.put(s.getSeatId(), s);
                out.add(s);
            }
            return out;
        });

        when(layoutRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(layoutStore.get(inv.getArgument(0))));
        when(layoutRepo.saveAndFlush(any(WookZoneLayoutV2Entity.class))).thenAnswer(inv -> {
            WookZoneLayoutV2Entity l = inv.getArgument(0);
            layoutStore.put(l.getZoneId(), l);
            return l;
        });

        when(analysisRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(analysisStore.get(inv.getArgument(0))));
        when(analysisRepo.findByAdminIdAndRequestId(anyLong(), anyString())).thenAnswer(inv -> {
            long aid = inv.getArgument(0);
            String rid = inv.getArgument(1);
            return analysisStore.values().stream()
                    .filter(a -> a.getAdminId().equals(aid) && a.getRequestId().equals(rid))
                    .findFirst();
        });
        when(analysisRepo.clearLatestForZone(anyLong(), any())).thenAnswer(inv -> {
            long zid = inv.getArgument(0);
            int count = 0;
            for (WookSeatPhotoAnalysisEntity a : analysisStore.values()) {
                if (a.getZoneId().equals(zid) && a.isLatest()) {
                    a.setLatest(false);
                    count++;
                }
            }
            return count;
        });
        when(analysisRepo.saveAndFlush(any(WookSeatPhotoAnalysisEntity.class))).thenAnswer(inv -> {
            WookSeatPhotoAnalysisEntity a = inv.getArgument(0);
            analysisStore.put(a.getAnalysisId(), a);
            return a;
        });

        when(mgmtRepo.findZoneByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(zoneStore.get(inv.getArgument(0))));
        when(mgmtRepo.findActiveSeatsByZoneForUpdate(anyLong())).thenAnswer(inv -> {
            long zid = inv.getArgument(0);
            return seatStore.values().stream()
                    .filter(s -> s.getZone().getZoneId().equals(zid) && !s.isRetired())
                    .sorted((a, b) -> Long.compare(a.getSeatId(), b.getSeatId()))
                    .toList();
        });
        when(mgmtRepo.findOpenRecordsBySeatIds(anyList())).thenAnswer(inv -> {
            List<Long> sids = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getExitTime() == null && r.getSeat() != null && sids.contains(r.getSeat().getSeatId()))
                    .toList();
        });
        when(mgmtRepo.findVehiclesPointingToSeats(anyList())).thenAnswer(inv -> {
            List<Long> sids = inv.getArgument(0);
            return vehicleStore.values().stream()
                    .filter(v -> v.getSeat() != null && sids.contains(v.getSeat().getSeatId()))
                    .toList();
        });
        when(mgmtRepo.findVehicleByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(vehicleStore.get(inv.getArgument(0))));
        when(mgmtRepo.clearVehicleSeatIfMatching(anyLong(), anyLong(), any())).thenAnswer(inv -> {
            long vid = inv.getArgument(0);
            long sid = inv.getArgument(1);
            VehicleEntity v = vehicleStore.get(vid);
            if (v != null && v.getSeat() != null && v.getSeat().getSeatId().equals(sid)) {
                ReflectionTestUtils.setField(v, "seat", null);
                return 1;
            }
            return 0;
        });

        when(recordRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(recordStore.get(inv.getArgument(0))));
        when(recordRepo.findOpenRecordsBySeat(anyLong())).thenAnswer(inv -> {
            long sid = inv.getArgument(0);
            return recordStore.values().stream()
                    .filter(r -> r.getExitTime() == null && r.getSeat() != null && r.getSeat().getSeatId().equals(sid))
                    .toList();
        });
        when(recordRepo.saveAndFlush(any(ParkingRecordEntity.class))).thenAnswer(inv -> {
            ParkingRecordEntity r = inv.getArgument(0);
            recordStore.put(r.getRecordId(), r);
            return r;
        });

        when(idemRepo.findByAdminIdAndScopeAndRequestId(anyLong(), anyString(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0) + "|" + inv.getArgument(1) + "|" + inv.getArgument(2);
            return Optional.ofNullable(idemStore.get(key));
        });
        when(idemRepo.saveAndFlush(any(WookParkingIdempotencyEntity.class))).thenAnswer(inv -> {
            WookParkingIdempotencyEntity e = inv.getArgument(0);
            String key = e.getAdminId() + "|" + e.getScope() + "|" + e.getRequestId();
            if (idemStore.containsKey(key)) {
                throw new DataIntegrityViolationException("duplicate idem");
            }
            idemStore.put(key, e);
            return e;
        });

        when(auditRepo.saveAndFlush(any(WookParkingAuditEntity.class))).thenAnswer(inv -> {
            WookParkingAuditEntity a = inv.getArgument(0);
            ReflectionTestUtils.setField(a, "auditId", auditSeq.getAndIncrement());
            auditStore.put(a.getAuditId(), a);
            return a;
        });

        // Toggle Firebase availability inside FirebasePushSender via reflection on its Optional
        ReflectionTestUtils.setField(firebasePushSender, "firebaseMessaging",
                Optional.of(firebaseMessaging));
        TestAppConfig.FIREBASE_ENABLED.set(firebaseAvailable);
    }

    private List<MemberEntity> filterMembersInMemory(
            MemberStatus excludedStatus,
            boolean hasKeyword,
            String pattern,
            String deviceRegistration,
            boolean filterByPlatform,
            Platform platform) {
        String kw = (hasKeyword && pattern.length() >= 2)
                ? pattern.substring(1, pattern.length() - 1)
                : "";
        return memberStore.values().stream()
                .filter(m -> m.getStatus() != excludedStatus)
                .filter(m -> !hasKeyword
                        || m.getLoginId().toLowerCase().contains(kw)
                        || m.getName().toLowerCase().contains(kw))
                .filter(m -> {
                    if ("ALL".equals(deviceRegistration) && !filterByPlatform) {
                        return true;
                    }
                    if ("UNREGISTERED".equals(deviceRegistration)) {
                        return installStore.values().stream()
                                .noneMatch(i -> i.getMemberId().equals(m.getMemberId()));
                    }
                    return installStore.values().stream()
                            .anyMatch(i -> i.getMemberId().equals(m.getMemberId())
                                    && (!filterByPlatform || i.getPlatform() == platform));
                })
                .sorted((a, b) -> Long.compare(a.getMemberId(), b.getMemberId()))
                .toList();
    }

    private static MemberEntity member(Long id, String loginId, String name, MemberStatus status) {
        return MemberEntity.builder().memberId(id).loginId(loginId).name(name)
                .password("x").grade(MemberGrade.NORMAL).status(status).build();
    }

    private static PushInstallationEntity inst(UUID id, Long memberId, String fid, Platform platform) {
        return PushInstallationEntity.builder().installationId(id).memberId(memberId)
                .fid(fid).platform(platform).updatedAt(FIXED_INSTANT).build();
    }

    private static SeatEntity seat(Long id, ZoneEntity zone, String no, OccupancyStatus status, boolean active) {
        SeatEntity s = new SeatEntity(zone, no, SeatType.NORMAL);
        ReflectionTestUtils.setField(s, "seatId", id);
        s.updateOccupancy(status, null);
        s.changeActive(active);
        return s;
    }

    private static String extractPart(String multipart, String name) {
        Pattern p = Pattern.compile("name=\"" + Pattern.quote(name) + "\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n(.*?)\\r\\n--", Pattern.DOTALL);
        Matcher m = p.matcher(multipart);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    static class SimpleTxManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() throws TransactionException { return new Object(); }
        @Override protected void doBegin(Object t, TransactionDefinition d) throws TransactionException {}
        @Override protected void doCommit(DefaultTransactionStatus s) throws TransactionException {}
        @Override protected void doRollback(DefaultTransactionStatus s) throws TransactionException {}
    }

    @EnableWebMvc
    @EnableWebSecurity
    @Import({
            WookBulkNoticeController.class,
            WookBulkNoticeService.class,
            WookBulkNoticeDispatchService.class,
            WookParkingManagementController.class,
            WookParkingFloorService.class,
            WookSeatPhotoReplacementService.class,
            WookSeatPhotoAnalysisClient.class,
            WookForceExitService.class,
            WookParkingHistoryService.class,
            MemberPushInstallationService.class,
            PushInstallationChangeNotifier.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class TestAppConfig {
        static final java.util.concurrent.atomic.AtomicReference<AtomicBoolean> FIREBASE_ENABLED =
                new java.util.concurrent.atomic.AtomicReference<>(new AtomicBoolean(true));

        @Bean Clock clock() { return Clock.fixed(FIXED_INSTANT, SEOUL); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean PlatformTransactionManager transactionManager() { return new SimpleTxManager(); }
        @Bean TransactionTemplate transactionTemplate(PlatformTransactionManager tm) { return new TransactionTemplate(tm); }
        @Bean FirebaseMessaging firebaseMessaging() { return mock(FirebaseMessaging.class); }
        @Bean FirebasePushSender firebasePushSender(FirebaseMessaging fm) {
            return new FirebasePushSender(Optional.of(fm)) {
                @Override public boolean isEnabled() { return FIREBASE_ENABLED.get().get(); }
            };
        }
        @Bean AdminRepository adminRepository() { return mock(AdminRepository.class); }
        @Bean MemberRepository memberRepository() { return mock(MemberRepository.class); }
        @Bean PushInstallationRepository pushInstallationRepository() { return mock(PushInstallationRepository.class); }
        @Bean WookBulkNoticeRepository wookBulkNoticeRepository() { return mock(WookBulkNoticeRepository.class); }
        @Bean WookNoticeRecipientSetRepository wookNoticeRecipientSetRepository() { return mock(WookNoticeRecipientSetRepository.class); }
        @Bean WookNoticeDeliveryRepository wookNoticeDeliveryRepository() { return mock(WookNoticeDeliveryRepository.class); }
        @Bean FloorRepository floorRepository() { return mock(FloorRepository.class); }
        @Bean ZoneRepository zoneRepository() { return mock(ZoneRepository.class); }
        @Bean ZoneService zoneService() { return mock(ZoneService.class); }
        @Bean SeatRepository seatRepository() { return mock(SeatRepository.class); }
        @Bean ParkingRecordRepository parkingRecordRepository() { return mock(ParkingRecordRepository.class); }
        @Bean WookZoneLayoutV2Repository wookZoneLayoutV2Repository() { return mock(WookZoneLayoutV2Repository.class); }
        @Bean WookSeatPhotoAnalysisRepository wookSeatPhotoAnalysisRepository() { return mock(WookSeatPhotoAnalysisRepository.class); }
        @Bean WookParkingManagementRepository wookParkingManagementRepository() { return mock(WookParkingManagementRepository.class); }
        @Bean WookParkingIdempotencyRepository wookParkingIdempotencyRepository() { return mock(WookParkingIdempotencyRepository.class); }
        @Bean WookParkingAuditRepository wookParkingAuditRepository() { return mock(WookParkingAuditRepository.class); }
        @Bean PaymentService paymentService() { return mock(PaymentService.class); }
        @Bean NotificationService notificationService() { return mock(NotificationService.class); }
        @Bean SseService sseService() { return mock(SseService.class); }
        @Bean EntityManager entityManager() { return mock(EntityManager.class); }
    }
}
