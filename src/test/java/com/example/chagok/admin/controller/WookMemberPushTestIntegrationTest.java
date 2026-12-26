package com.example.chagok.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookMemberPushTestRepository;
import com.example.chagok.admin.service.WookMemberPushTestService;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.config.FirebasePushConfig;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.controller.LocalPushTestController;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.MemberPushInstallationService;
import com.example.chagok.notification.service.PushInstallationChangeNotifier;
import com.example.chagok.notification.sse.SseService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.google.api.client.json.gson.GsonFactory;
import com.google.firebase.ErrorCode;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WookMemberPushTestIntegrationTest {

    private static final String BASE = "/api/admin/wook-push-test";
    private static final long ADMIN_ID = 1L;
    private static final long DELETED_ADMIN_ID = 999L;
    private static final long MEMBER_A_ID = 20L;
    private static final long MEMBER_B_ID = 21L;
    private static final long WITHDRAWN_MEMBER_ID = 22L;

    private static final UUID WEB_INSTALLATION_ID = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111");
    private static final UUID ANDROID_INSTALLATION_ID = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222");
    private static final UUID OTHER_MEMBER_INSTALLATION_ID = UUID.fromString("cccccccc-3333-4333-8333-333333333333");
    private static final String WEB_FID = "secret-web-fid-token-001";
    private static final String ANDROID_FID = "secret-android-fid-token-002";
    private static final String OTHER_FID = "secret-other-fid-token-003";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private AnnotationConfigWebApplicationContext app;
    private MockMvc mvc;

    private AdminRepository adminRepository;
    private MemberRepository memberRepository;
    private WookMemberPushTestRepository pushTestRepository;
    private PushInstallationRepository pushInstallationRepository;
    private FirebaseMessaging firebase;

    private String adminBearer;
    private String deletedAdminBearer;
    private String memberBearer;

    private BranchEntity branch1;
    private FloorEntity floorB1;
    private ZoneEntity zoneA;
    private SeatEntity seatA01;
    private MemberEntity memberA;
    private MemberEntity memberB;
    private MemberEntity withdrawnMember;

    @BeforeAll
    void startAppContext() {
        app = startApp("local");
        mvc = mockMvc(app);
        adminRepository = app.getBean(AdminRepository.class);
        memberRepository = app.getBean(MemberRepository.class);
        pushTestRepository = app.getBean(WookMemberPushTestRepository.class);
        pushInstallationRepository = app.getBean(PushInstallationRepository.class);
        firebase = app.getBean(FirebaseMessaging.class);

        JwtProvider jwt = app.getBean(JwtProvider.class);
        adminBearer = "Bearer " + jwt.createToken(ADMIN_ID, LoginUser.ROLE_ADMIN);
        deletedAdminBearer = "Bearer " + jwt.createToken(DELETED_ADMIN_ID, LoginUser.ROLE_ADMIN);
        memberBearer = "Bearer " + jwt.createToken(MEMBER_A_ID, LoginUser.ROLE_MEMBER);
    }

    @AfterAll
    void stopAppContext() {
        if (app != null) {
            app.close();
        }
    }

    @BeforeEach
    void resetMocks() {
        reset(adminRepository, memberRepository, pushTestRepository, pushInstallationRepository, firebase);

        branch1 = BranchEntity.builder().branchId(1L).branchCode("GN001").name("강남점")
                .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0)).status(BranchStatus.OPERATING).build();
        floorB1 = FloorEntity.builder().floorId(10L).branch(branch1).floorName("B1")
                .floorOrder(-1).floorType(FloorType.NORMAL).active(true).build();
        zoneA = new ZoneEntity(floorB1, "A", "엘리베이터 인접");
        ReflectionTestUtils.setField(zoneA, "zoneId", 100L);
        seatA01 = new SeatEntity(zoneA, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seatA01, "seatId", 1001L);
        seatA01.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 24, 14, 0));

        AdminEntity admin = AdminEntity.builder().adminId(ADMIN_ID).branch(branch1)
                .name("관리자").loginId("admin1").password("hashed-admin-pw").build();
        when(adminRepository.findById(ADMIN_ID)).thenReturn(Optional.of(admin));
        when(adminRepository.findById(DELETED_ADMIN_ID)).thenReturn(Optional.empty());

        memberA = MemberEntity.builder().memberId(MEMBER_A_ID).loginId("web20").name("김차곡")
                .password("hashed-secret-pw").grade(MemberGrade.NORMAL).status(MemberStatus.ACTIVE).build();
        memberB = MemberEntity.builder().memberId(MEMBER_B_ID).loginId("nodata").name("무기기회원")
                .password("hashed-secret-pw-2").grade(MemberGrade.NORMAL).status(MemberStatus.ACTIVE).build();
        withdrawnMember = MemberEntity.builder().memberId(WITHDRAWN_MEMBER_ID).loginId("gone").name("탈퇴회원")
                .password("hashed-secret-pw-3").grade(MemberGrade.NORMAL).status(MemberStatus.WITHDRAWN).build();

        when(memberRepository.findById(MEMBER_A_ID)).thenReturn(Optional.of(memberA));
        when(memberRepository.findById(MEMBER_B_ID)).thenReturn(Optional.of(memberB));
        when(memberRepository.findById(WITHDRAWN_MEMBER_ID)).thenReturn(Optional.of(withdrawnMember));
    }

    @Test
    void enforcesRealAdminAuthAndLocalProfileScope() throws Exception {
        mvc.perform(get(BASE + "/members")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/members").header(HttpHeaders.AUTHORIZATION, memberBearer))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/members").header(HttpHeaders.AUTHORIZATION, deletedAdminBearer))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/members/" + WITHDRAWN_MEMBER_ID + "/context")
                .header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isBadRequest());

        try (var nonLocal = startApp()) {
            MockMvc nonLocalMvc = mockMvc(nonLocal);
            nonLocalMvc.perform(get(BASE + "/members").header(HttpHeaders.AUTHORIZATION, adminBearer))
                    .andExpect(status().isNotFound());
            nonLocalMvc.perform(post(BASE + "/send").header(HttpHeaders.AUTHORIZATION, adminBearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void searchesMembersIncludingZeroDeviceMembersAndReturnsMultiVehicleAndEmptyContextsWithoutSecrets() throws Exception {
        when(pushTestRepository.searchSelectableMembersByPattern(MemberStatus.WITHDRAWN, "%web%"))
                .thenReturn(List.of(memberA));
        when(pushTestRepository.findSelectableMembers(MemberStatus.WITHDRAWN))
                .thenReturn(List.of(memberA, memberB));
        when(pushTestRepository.countInstallationsByMemberIds(anyList()))
                .thenReturn(List.<Object[]>of(new Object[] { MEMBER_A_ID, 2L }));

        // 1) Search with keyword
        String searchBody = mvc.perform(get(BASE + "/members").param("keyword", "web")
                .header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode searchJson = jsonMapper.readTree(searchBody);
        assertThat(searchJson).hasSize(1);
        assertThat(searchJson.get(0).path("memberId").asLong()).isEqualTo(MEMBER_A_ID);
        assertThat(searchJson.get(0).path("loginId").asString()).isEqualTo("web20");
        assertThat(searchJson.get(0).path("installationCount").asLong()).isEqualTo(2L);

        // 2) Search without keyword includes member with 0 devices
        String allBody = mvc.perform(get(BASE + "/members").header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode allJson = jsonMapper.readTree(allBody);
        assertThat(allJson).hasSize(2);
        assertThat(allJson.get(1).path("memberId").asLong()).isEqualTo(MEMBER_B_ID);
        assertThat(allJson.get(1).path("installationCount").asLong()).isEqualTo(0L);

        // 3) Context with 3 approved vehicles: PARKED (full location), ENTERED (seat=null -> partial location), UNPARKED (null/null)
        VehicleEntity vParked = new VehicleEntity("1234", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(vParked, "vehicleId", 35L);
        ReflectionTestUtils.setField(vParked, "seat", seatA01);

        VehicleEntity vEntered = new VehicleEntity("56나7890", "중", VehicleType.EV);
        ReflectionTestUtils.setField(vEntered, "vehicleId", 36L);

        VehicleEntity vUnparked = new VehicleEntity("99다9999", "소", VehicleType.NORMAL);
        ReflectionTestUtils.setField(vUnparked, "vehicleId", 37L);

        RegisterEntity reg1 = new RegisterEntity(memberA, vParked, RegisterStatus.APPROVED);
        RegisterEntity reg2 = new RegisterEntity(memberA, vEntered, RegisterStatus.APPROVED);
        RegisterEntity reg3 = new RegisterEntity(memberA, vUnparked, RegisterStatus.APPROVED);

        ParkingRecordEntity openParked = ParkingRecordEntity.builder()
                .recordId(501L).branch(branch1).seat(seatA01).vehicle(vParked)
                .entryTime(LocalDateTime.of(2026, 12, 24, 14, 0)).exitTime(null).status(RecordStatus.PARKED).build();
        ParkingRecordEntity openEntered = ParkingRecordEntity.builder()
                .recordId(502L).branch(branch1).seat(null).vehicle(vEntered)
                .entryTime(LocalDateTime.of(2026, 12, 24, 14, 10)).exitTime(null).status(RecordStatus.ENTERED).build();

        PushInstallationEntity webInst = PushInstallationEntity.builder()
                .installationId(WEB_INSTALLATION_ID).memberId(MEMBER_A_ID)
                .fid(WEB_FID).platform(Platform.WEB).updatedAt(Instant.parse("2026-12-24T05:00:00Z")).build();
        PushInstallationEntity androidInst = PushInstallationEntity.builder()
                .installationId(ANDROID_INSTALLATION_ID).memberId(MEMBER_A_ID)
                .fid(ANDROID_FID).platform(Platform.ANDROID).updatedAt(Instant.parse("2026-12-24T04:00:00Z")).build();

        when(pushTestRepository.findInstallationsByMemberId(MEMBER_A_ID)).thenReturn(List.of(webInst, androidInst));
        when(pushTestRepository.findApprovedRegistersWithVehicle(MEMBER_A_ID, RegisterStatus.APPROVED))
                .thenReturn(List.of(reg1, reg2, reg3));
        when(pushTestRepository.findOpenRecordsWithLocationByVehicleIds(List.of(35L, 36L, 37L)))
                .thenReturn(List.of(openParked, openEntered));

        String ctxBody = mvc.perform(get(BASE + "/members/" + MEMBER_A_ID + "/context")
                .header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // Verify zero leakage of FID or password
        assertThat(ctxBody).doesNotContain(WEB_FID, ANDROID_FID, "hashed-secret-pw", "fid");

        JsonNode ctx = jsonMapper.readTree(ctxBody);
        assertThat(ctx.path("member").path("loginId").asString()).isEqualTo("web20");
        assertThat(ctx.path("firebaseEnabled").asBoolean()).isTrue();
        assertThat(ctx.path("installations")).hasSize(2);
        assertThat(ctx.path("vehicles")).hasSize(3);

        JsonNode parkedItem = ctx.path("vehicles").get(0);
        assertThat(parkedItem.path("vehicle").path("plateNumber").asString()).isEqualTo("1234");
        assertThat(parkedItem.path("record").path("status").asString()).isEqualTo("PARKED");
        assertThat(parkedItem.path("location").path("branchName").asString()).isEqualTo("강남점");
        assertThat(parkedItem.path("location").path("floorName").asString()).isEqualTo("B1");
        assertThat(parkedItem.path("location").path("zoneName").asString()).isEqualTo("A");
        assertThat(parkedItem.path("location").path("seatNo").asString()).isEqualTo("A-01");

        JsonNode enteredItem = ctx.path("vehicles").get(1);
        assertThat(enteredItem.path("record").path("status").asString()).isEqualTo("ENTERED");
        assertThat(enteredItem.path("location").path("branchName").asString()).isEqualTo("강남점");
        assertThat(enteredItem.path("location").path("floorName").isNull()).isTrue();
        assertThat(enteredItem.path("location").path("zoneName").isNull()).isTrue();
        assertThat(enteredItem.path("location").path("seatNo").isNull()).isTrue();

        JsonNode unparkedItem = ctx.path("vehicles").get(2);
        assertThat(unparkedItem.path("record").isNull()).isTrue();
        assertThat(unparkedItem.path("location").isNull()).isTrue();

        // 4) Member with no vehicles and no devices
        when(pushTestRepository.findInstallationsByMemberId(MEMBER_B_ID)).thenReturn(List.of());
        when(pushTestRepository.findApprovedRegistersWithVehicle(MEMBER_B_ID, RegisterStatus.APPROVED))
                .thenReturn(List.of());
        String emptyBody = mvc.perform(get(BASE + "/members/" + MEMBER_B_ID + "/context")
                .header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode emptyCtx = jsonMapper.readTree(emptyBody);
        assertThat(emptyCtx.path("installations")).isEmpty();
        assertThat(emptyCtx.path("vehicles")).isEmpty();
    }

    @Test
    void sendsCustomTitleAndBodyToOwnedWebAndAndroidDevicesBlocksOtherOwnersAndPreservesExistingAdminTest()
            throws Exception {
        PushInstallationEntity webInst = PushInstallationEntity.builder()
                .installationId(WEB_INSTALLATION_ID).memberId(MEMBER_A_ID)
                .fid(WEB_FID).platform(Platform.WEB).updatedAt(Instant.now()).build();
        PushInstallationEntity androidInst = PushInstallationEntity.builder()
                .installationId(ANDROID_INSTALLATION_ID).memberId(MEMBER_A_ID)
                .fid(ANDROID_FID).platform(Platform.ANDROID).updatedAt(Instant.now()).build();

        when(pushInstallationRepository.findByInstallationIdAndMemberId(WEB_INSTALLATION_ID, MEMBER_A_ID))
                .thenReturn(Optional.of(webInst));
        when(pushInstallationRepository.findByInstallationIdAndMemberId(ANDROID_INSTALLATION_ID, MEMBER_A_ID))
                .thenReturn(Optional.of(androidInst));
        when(pushInstallationRepository.findByInstallationIdAndMemberId(OTHER_MEMBER_INSTALLATION_ID, MEMBER_A_ID))
                .thenReturn(Optional.empty());
        when(pushInstallationRepository.findById(ANDROID_INSTALLATION_ID))
                .thenReturn(Optional.of(androidInst));

        // 1) WEB device -> data-only with custom title/body and type=TEST (no notification field)
        mvc.perform(post(BASE + "/send")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "memberId": 20,
                          "installationId": "%s",
                          "title": "주차 확인 안내",
                          "body": "1234 차량이 강남점 B1 A-01에 주차되었습니다."
                        }
                        """.formatted(WEB_INSTALLATION_ID)))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        var webCaptor = ArgumentCaptor.forClass(Message.class);
        verify(firebase).send(webCaptor.capture());
        JsonNode webMsg = jsonMapper.readTree(GsonFactory.getDefaultInstance().toString(webCaptor.getValue()));
        assertThat(webMsg.path("fid").asString()).isEqualTo(WEB_FID);
        assertThat(webMsg.path("data").path("type").asString()).isEqualTo("TEST");
        assertThat(webMsg.path("data").path("title").asString()).isEqualTo("주차 확인 안내");
        assertThat(webMsg.path("data").path("body").asString()).isEqualTo("1234 차량이 강남점 B1 A-01에 주차되었습니다.");
        assertThat(webMsg.has("notification")).isFalse();

        // 2) ANDROID device -> notification with custom title/body and data.type=TEST
        reset(firebase);
        mvc.perform(post(BASE + "/send")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "memberId": 20,
                          "installationId": "%s",
                          "title": "출차 안내",
                          "body": "차량 이동이 필요합니다."
                        }
                        """.formatted(ANDROID_INSTALLATION_ID)))
                .andExpect(status().isNoContent());

        var androidCaptor = ArgumentCaptor.forClass(Message.class);
        verify(firebase).send(androidCaptor.capture());
        JsonNode androidMsg = jsonMapper.readTree(GsonFactory.getDefaultInstance().toString(androidCaptor.getValue()));
        assertThat(androidMsg.path("fid").asString()).isEqualTo(ANDROID_FID);
        assertThat(androidMsg.path("notification").path("title").asString()).isEqualTo("출차 안내");
        assertThat(androidMsg.path("notification").path("body").asString()).isEqualTo("차량 이동이 필요합니다.");
        assertThat(androidMsg.path("data").path("type").asString()).isEqualTo("TEST");

        // 3) Another member's installationId -> 404, never calls Firebase
        reset(firebase);
        mvc.perform(post(BASE + "/send")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "memberId": 20,
                          "installationId": "%s",
                          "title": "차단 테스트",
                          "body": "타 회원 기기"
                        }
                        """.formatted(OTHER_MEMBER_INSTALLATION_ID)))
                .andExpect(status().isNotFound());
        verifyNoInteractions(firebase);

        // 4) Validation: blank title / blank body / too long -> 400
        mvc.perform(post(BASE + "/send")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"memberId":20,"installationId":"%s","title":"   ","body":"내용"}
                        """.formatted(WEB_INSTALLATION_ID)))
                .andExpect(status().isBadRequest());
        mvc.perform(post(BASE + "/send")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"memberId":20,"installationId":"%s","title":"제목","body":"%s"}
                        """.formatted(WEB_INSTALLATION_ID, "a".repeat(501))))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(firebase);

        // 5) UNREGISTERED cleanup reuses deleteOwnedWithFid
        FirebaseMessagingException unregistered = mock(FirebaseMessagingException.class);
        when(unregistered.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
        when(unregistered.getErrorCode()).thenReturn(ErrorCode.NOT_FOUND);
        doThrow(unregistered).when(firebase).send(any(Message.class));

        mvc.perform(post(BASE + "/send")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"memberId":20,"installationId":"%s","title":"제목","body":"내용"}
                        """.formatted(WEB_INSTALLATION_ID)))
                .andExpect(status().isNotFound());
        verify(pushInstallationRepository).deleteOwnedWithFid(WEB_INSTALLATION_ID, MEMBER_A_ID, WEB_FID);

        // 6) Existing /api/admin/push/test fixed-message compatibility still works
        reset(firebase);
        mvc.perform(post("/api/admin/push/test")
                .header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"installationId\":\"" + ANDROID_INSTALLATION_ID + "\"}"))
                .andExpect(status().isNoContent());

        var legacyCaptor = ArgumentCaptor.forClass(Message.class);
        verify(firebase).send(legacyCaptor.capture());
        JsonNode legacyMsg = jsonMapper.readTree(GsonFactory.getDefaultInstance().toString(legacyCaptor.getValue()));
        assertThat(legacyMsg.path("notification").path("title").asString()).isEqualTo("차곡 테스트");
        assertThat(legacyMsg.path("notification").path("body").asString()).isEqualTo("버튼 연결 성공");
    }

    private static AnnotationConfigWebApplicationContext startApp(String... profiles) {
        var ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        ctx.getEnvironment().setActiveProfiles(profiles);
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test-props", Map.of(
                "jwt.secret", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "jwt.expiration-ms", "300000",
                "app.push.firebase.project-id", "",
                "TEST_PUSH_INSTALLATION_ID", "")));
        ctx.register(TestApplication.class);
        if (List.of(profiles).contains("no-firebase")) {
            ctx.register(FirebasePushConfig.class);
        }
        ctx.refresh();
        return ctx;
    }

    private static MockMvc mockMvc(AnnotationConfigWebApplicationContext ctx) {
        return MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
    }

    @EnableWebMvc
    @EnableWebSecurity
    @Import({
            WookMemberPushTestController.class,
            WookMemberPushTestService.class,
            LocalPushTestController.class,
            MemberPushInstallationService.class,
            PushInstallationChangeNotifier.class,
            FirebasePushSender.class,
            AccessChecker.class,
            SecurityConfig.class,
            JwtProvider.class,
            GlobalExceptionHandler.class
    })
    static class TestApplication {
        @Bean AdminRepository adminRepository() { return mock(AdminRepository.class); }
        @Bean MemberRepository memberRepository() { return mock(MemberRepository.class); }
        @Bean WookMemberPushTestRepository wookMemberPushTestRepository() { return mock(WookMemberPushTestRepository.class); }
        @Bean PushInstallationRepository pushInstallationRepository() { return mock(PushInstallationRepository.class); }
        @Bean SseService sseService() { return mock(SseService.class); }
        @Bean @Profile("!no-firebase") FirebaseMessaging firebaseMessaging() { return mock(FirebaseMessaging.class); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
