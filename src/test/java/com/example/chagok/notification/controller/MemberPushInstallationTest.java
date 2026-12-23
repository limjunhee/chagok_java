package com.example.chagok.notification.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.FirebasePushConfig;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.AuthCookie;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.controller.MemberController;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.member.service.MemberService;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.MemberPushInstallationService;
import com.example.chagok.notification.service.PushInstallationChangeNotifier;
import com.example.chagok.notification.sse.SseService;
import com.example.chagok.register.repository.RegisterRepository;
import com.google.api.client.json.gson.GsonFactory;
import com.google.firebase.ErrorCode;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemberPushInstallationTest {
    private static final String PATH = "/api/me/push-installations/{installationId}";
    private static final String TEST_PATH = PATH + "/test";
    private static final String ADMIN_TEST_PATH = "/api/admin/push/test";
    private static final String ADMIN_TARGETS_PATH = ADMIN_TEST_PATH + "/targets";
    private static final long OWNER_ID = 1L;
    private static final long NEXT_OWNER_ID = 2L;
    private static final UUID INSTALLATION_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER_INSTALLATION_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final String FID = "ca1Bc2De3Fg4Hi5Jk6Lm7N";
    private static final String REFRESHED_FID = "db2Cd3Ef4Gh5Ij6Kl7Mn8O";
    private static final String OTHER_FID = "ec3De4Fg5Hi6Jk7Lm8No9P";

    private final Map<UUID, PushInstallationEntity> installations = new HashMap<>();
    private AnnotationConfigWebApplicationContext app;
    private MockMvc mvc;
    private PushInstallationRepository repository;
    private MemberRepository members;
    private FirebaseMessaging firebase;
    private SseService sse;
    private String ownerBearer;
    private String nextOwnerBearer;
    private String adminBearer;

    @BeforeAll
    void startLocalApp() {
        app = startApp("local");
        mvc = mockMvc(app);
        repository = app.getBean(PushInstallationRepository.class);
        members = app.getBean(MemberRepository.class);
        firebase = app.getBean(FirebaseMessaging.class);
        sse = app.getBean(SseService.class);
        var jwt = app.getBean(JwtProvider.class);
        ownerBearer = bearer(jwt, OWNER_ID, LoginUser.ROLE_MEMBER);
        nextOwnerBearer = bearer(jwt, NEXT_OWNER_ID, LoginUser.ROLE_MEMBER);
        adminBearer = bearer(jwt, OWNER_ID, LoginUser.ROLE_ADMIN);
    }

    @AfterAll
    void closeLocalApp() {
        if (app != null) {
            app.close();
        }
    }

    @BeforeEach
    void resetDoubles() throws FirebaseMessagingException {
        installations.clear();
        reset(repository, members, firebase, sse);
        when(members.findByMemberIdForUpdate(OWNER_ID)).thenReturn(Optional.of(activeMember(OWNER_ID)));
        when(members.findByMemberIdForUpdate(NEXT_OWNER_ID)).thenReturn(Optional.of(activeMember(NEXT_OWNER_ID)));

        doAnswer(call -> {
            storeInstallation(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                    Platform.valueOf(call.getArgument(3)));
            return null;
        }).when(repository).upsert(any(UUID.class), anyString(), anyLong(), anyString());
        when(repository.findById(any(UUID.class))).thenAnswer(call ->
                Optional.ofNullable(installations.get(call.getArgument(0))));
        when(repository.findTop100ByOrderByUpdatedAtDescInstallationIdAsc()).thenAnswer(call ->
                List.copyOf(installations.values()));
        when(repository.findByInstallationIdAndMemberId(any(UUID.class), anyLong())).thenAnswer(call ->
                Optional.ofNullable(installations.get(call.getArgument(0)))
                        .filter(installation -> installation.getMemberId().equals(call.getArgument(1))));
        doAnswer(call -> {
            installations.values().removeIf(installation -> installation.getInstallationId().equals(call.getArgument(0))
                    && installation.getMemberId().equals(call.getArgument(1)));
            return null;
        }).when(repository).deleteOwned(any(UUID.class), anyLong());
        doAnswer(call -> {
            installations.values().removeIf(installation -> installation.getInstallationId().equals(call.getArgument(0))
                    && installation.getMemberId().equals(call.getArgument(1))
                    && installation.getFid().equals(call.getArgument(2)));
            return null;
        }).when(repository).deleteOwnedWithFid(any(UUID.class), anyLong(), anyString());
        doAnswer(call -> {
            installations.values().removeIf(installation -> installation.getMemberId().equals(call.getArgument(0)));
            return null;
        }).when(repository).deleteByMemberId(anyLong());

        when(firebase.send(any(Message.class))).thenReturn("projects/test/messages/1");
    }

    @Test
    void requiresAnAdminForTheAdminTestRoute() throws Exception {
        mvc.perform(post(ADMIN_TEST_PATH)).andExpect(status().isUnauthorized());
        mvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, ownerBearer))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository, firebase);
    }

    @Test
    void onlyAdminsCanListTargetsAndTheCookieResponseDoesNotExposeFids() throws Exception {
        mvc.perform(get(ADMIN_TARGETS_PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN_TARGETS_PATH).header(HttpHeaders.AUTHORIZATION, ownerBearer))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository, firebase);

        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        var adminCookie = new Cookie(AuthCookie.NAME, adminBearer.substring("Bearer ".length()));
        String response = mvc.perform(get(ADMIN_TARGETS_PATH).cookie(adminCookie))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var json = app.getBean(JsonMapper.class).readTree(response);
        assertThat(json.path("firebaseEnabled").asBoolean()).isTrue();
        assertThat(json.path("installations").get(0).path("installationId").asString())
                .isEqualTo(INSTALLATION_ID.toString());
        assertThat(response).doesNotContain(FID).doesNotContain("\"fid\"");
        verifyNoInteractions(firebase);
    }

    @Test
    void explicitAdminSelectionOverridesTheConfiguredDefault() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        register(nextOwnerBearer, OTHER_INSTALLATION_ID, OTHER_FID, "ANDROID");
        mvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"installationId\":\"" + OTHER_INSTALLATION_ID + "\"}"))
                .andExpect(status().isNoContent());
        var capture = ArgumentCaptor.forClass(Message.class);
        verify(firebase).send(capture.capture());
        var message = app.getBean(JsonMapper.class).readTree(GsonFactory.getDefaultInstance().toString(capture.getValue()));
        assertThat(message.path("fid").asString()).isEqualTo(OTHER_FID);
    }

    @Test
    void anExplicitTargetWorksWithAnEmptyEnvAndInvalidBodiesNeverFallBack() throws Exception {
        try (var noTargetApp = startApp("local", "no-target")) {
            var noTargetMvc = mockMvc(noTargetApp);
            var noTargetRepository = noTargetApp.getBean(PushInstallationRepository.class);
            when(noTargetRepository.findById(OTHER_INSTALLATION_ID)).thenReturn(Optional.of(
                    PushInstallationEntity.builder().installationId(OTHER_INSTALLATION_ID)
                            .memberId(OWNER_ID).fid(OTHER_FID).platform(Platform.ANDROID).build()));

            noTargetMvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                    .andExpect(status().isServiceUnavailable());
            for (String body : List.of("{}", "{\"installationId\":null}", "{\"installationId\":\"invalid\"}")) {
                noTargetMvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
            }
            noTargetMvc.perform(get(ADMIN_TARGETS_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                    .andExpect(status().isOk());
            verifyNoInteractions(noTargetApp.getBean(FirebaseMessaging.class));
            noTargetMvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"installationId\":\"" + OTHER_INSTALLATION_ID + "\"}"))
                    .andExpect(status().isNoContent());
        }
    }

    @Test
    void adminSendsTheConfiguredInstallationsCurrentFidAndExactPayload() throws Exception {
        register(nextOwnerBearer, INSTALLATION_ID, FID, "ANDROID");
        register(ownerBearer, OTHER_INSTALLATION_ID, OTHER_FID, "ANDROID");
        register(nextOwnerBearer, INSTALLATION_ID, REFRESHED_FID, "ANDROID");

        mvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isNoContent()).andExpect(content().string(""));

        var capture = ArgumentCaptor.forClass(Message.class);
        verify(firebase).send(capture.capture());
        String json = GsonFactory.getDefaultInstance().toString(capture.getValue());
        var message = app.getBean(JsonMapper.class).readTree(json);
        assertThat(message.path("fid").asString()).isEqualTo(REFRESHED_FID);
        assertThat(message.path("notification").path("title").asString()).isEqualTo("차곡 테스트");
        assertThat(message.path("notification").path("body").asString()).isEqualTo("버튼 연결 성공");
        assertThat(message.path("data").path("type").asString()).isEqualTo("TEST");
    }

    @Test
    void adminSendFailsWhenTheInstallationIsMissingOrFirebaseIsUnavailable() throws Exception {
        mvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isNotFound());
        verifyNoInteractions(firebase);

        register(nextOwnerBearer, INSTALLATION_ID, FID, "ANDROID");
        doThrow(fcmFailure(MessagingErrorCode.UNAVAILABLE, ErrorCode.UNAVAILABLE))
                .when(firebase).send(any(Message.class));
        mvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void requiresMemberBearerForRegistrationDeletionAndTestSend() throws Exception {
        mvc.perform(registration(INSTALLATION_ID, FID, "ANDROID")).andExpect(status().isUnauthorized());
        mvc.perform(delete(PATH, INSTALLATION_ID)).andExpect(status().isUnauthorized());
        mvc.perform(post(TEST_PATH, INSTALLATION_ID)).andExpect(status().isUnauthorized());

        var memberCookie = new Cookie(AuthCookie.NAME, ownerBearer.substring("Bearer ".length()));
        mvc.perform(registration(INSTALLATION_ID, FID, "ANDROID").cookie(memberCookie))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete(PATH, INSTALLATION_ID).cookie(memberCookie)).andExpect(status().isUnauthorized());
        mvc.perform(post(TEST_PATH, INSTALLATION_ID).cookie(memberCookie)).andExpect(status().isUnauthorized());

        mvc.perform(registration(INSTALLATION_ID, FID, "ANDROID").header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isForbidden());
        mvc.perform(delete(PATH, INSTALLATION_ID).header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isForbidden());
        mvc.perform(post(TEST_PATH, INSTALLATION_ID).header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository, firebase);
    }

    @Test
    void rejectsInvalidUuidFidAndPlatform() throws Exception {
        mvc.perform(put(PATH, "not-a-uuid").header(HttpHeaders.AUTHORIZATION, ownerBearer)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"fid":"%s","platform":"ANDROID"}
                        """.formatted(FID)))
                .andExpect(status().isBadRequest());

        for (String body : List.of(
                """
                {"platform":"ANDROID"}
                """,
                """
                {"fid":"   ","platform":"ANDROID"}
                """,
                """
                {"fid":"too-long-%s","platform":"ANDROID"}
                """.formatted("a".repeat(255)),
                """
                {"fid":"%s"}
                """.formatted(FID),
                """
                {"fid":"%s","platform":"IOS"}
                """.formatted(FID),
                """
                {"fid":"%s","platform":0}
                """.formatted(FID))) {
            mvc.perform(put(PATH, INSTALLATION_ID).header(HttpHeaders.AUTHORIZATION, ownerBearer)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(repository, firebase);
    }

    @Test
    void rejectsRegistrationWithTheJwtOfAMissingMember() throws Exception {
        when(members.findByMemberIdForUpdate(OWNER_ID)).thenReturn(Optional.empty());

        mvc.perform(registration(INSTALLATION_ID, FID, "ANDROID").header(HttpHeaders.AUTHORIZATION, ownerBearer))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository, firebase);
    }

    @Test
    void withdrawalRemovesOnlyTheMembersInstallationsAndTheirJwtCannotRegisterAgain() throws Exception {
        UUID nextOwnerInstallation = UUID.fromString("33333333-3333-4333-8333-333333333333");
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        register(ownerBearer, OTHER_INSTALLATION_ID, OTHER_FID, "WEB");
        register(nextOwnerBearer, nextOwnerInstallation, REFRESHED_FID, "ANDROID");

        mvc.perform(delete("/delete_member").param("memberId", Long.toString(OWNER_ID))
                .header(HttpHeaders.AUTHORIZATION, ownerBearer)).andExpect(status().isNoContent());

        assertThat(installations).containsOnlyKeys(nextOwnerInstallation);
        assertThat(members.findByMemberIdForUpdate(OWNER_ID).orElseThrow().getStatus()).isEqualTo(MemberStatus.WITHDRAWN);
        mvc.perform(registration(INSTALLATION_ID, FID, "ANDROID").header(HttpHeaders.AUTHORIZATION, ownerBearer))
                .andExpect(status().isForbidden());
        verify(repository).deleteByMemberId(OWNER_ID);
    }

    @Test
    void registersMultipleInstallationsAndReplacesTheFidForTheSameInstallation() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        assertThat(installations).hasSize(1);

        register(ownerBearer, OTHER_INSTALLATION_ID, OTHER_FID, "WEB");
        register(ownerBearer, INSTALLATION_ID, REFRESHED_FID, "ANDROID");

        assertThat(installations).hasSize(2);
        assertThat(installations.get(INSTALLATION_ID).getFid()).isEqualTo(REFRESHED_FID);
        assertThat(installations.get(INSTALLATION_ID).getMemberId()).isEqualTo(OWNER_ID);
        assertThat(installations.get(OTHER_INSTALLATION_ID).getFid()).isEqualTo(OTHER_FID);
        verify(repository).upsert(OTHER_INSTALLATION_ID, OTHER_FID, OWNER_ID, "WEB");
        verifyNoInteractions(firebase);
    }

    @Test
    void transfersOwnershipAndAllowsOnlyTheCurrentOwnerToTestAndRemoveTheInstallation() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        register(nextOwnerBearer, INSTALLATION_ID, FID, "ANDROID");

        sendTest(ownerBearer, INSTALLATION_ID).andExpect(status().isNotFound());
        verifyNoInteractions(firebase);
        remove(ownerBearer, INSTALLATION_ID);
        assertThat(installations).hasSize(1);
        assertThat(installations.get(INSTALLATION_ID).getMemberId()).isEqualTo(NEXT_OWNER_ID);

        sendTest(nextOwnerBearer, INSTALLATION_ID).andExpect(status().isNoContent());
        remove(nextOwnerBearer, INSTALLATION_ID);
        remove(nextOwnerBearer, INSTALLATION_ID);
        sendTest(nextOwnerBearer, INSTALLATION_ID).andExpect(status().isNotFound());
        assertThat(installations).isEmpty();
        verify(firebase).send(any(Message.class));
    }

    @Test
    void legacyLogoutDeleteDoesNotRemoveTheInstallationWithoutExplicitConfirmation() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        reset(sse);

        mvc.perform(delete(PATH, INSTALLATION_ID).header(HttpHeaders.AUTHORIZATION, ownerBearer))
                .andExpect(status().isNoContent());
        mvc.perform(delete(PATH, INSTALLATION_ID).param("confirm", "false")
                .header(HttpHeaders.AUTHORIZATION, ownerBearer)).andExpect(status().isNoContent());

        assertThat(installations).containsKey(INSTALLATION_ID);
        verify(repository, never()).deleteOwned(any(UUID.class), anyLong());
        verifyNoInteractions(firebase);
        verifyNoInteractions(sse);

        // 명시적인 해제만 기존 소유자 검사를 거쳐 삭제됩니다.
        remove(ownerBearer, INSTALLATION_ID);
        assertThat(installations).doesNotContainKey(INSTALLATION_ID);
    }

    @Test
    void registrationAndExplicitDisconnectSignalAdminsAndReloadedTargetsExcludeTheDevice() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        verify(sse).broadcast(PushInstallationChangeNotifier.PUSH_INSTALLATIONS_CHANGED, "changed");
        reset(sse);

        remove(ownerBearer, INSTALLATION_ID);

        verify(sse).broadcast(PushInstallationChangeNotifier.PUSH_INSTALLATIONS_CHANGED, "changed");
        String response = mvc.perform(get(ADMIN_TARGETS_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(app.getBean(JsonMapper.class).readTree(response).path("installations").isEmpty()).isTrue();
    }

    @Test
    void sendsOnlyTheRequestedInstallationItsCurrentFidAndTestPayload() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        register(ownerBearer, OTHER_INSTALLATION_ID, OTHER_FID, "ANDROID");
        register(ownerBearer, INSTALLATION_ID, REFRESHED_FID, "ANDROID");

        sendTest(ownerBearer, INSTALLATION_ID).andExpect(status().isNoContent()).andExpect(content().string(""));

        var capture = ArgumentCaptor.forClass(Message.class);
        verify(firebase).send(capture.capture());
        String json = GsonFactory.getDefaultInstance().toString(capture.getValue());
        var message = app.getBean(JsonMapper.class).readTree(json);
        assertThat(message.path("fid").asString()).isEqualTo(REFRESHED_FID);
        assertThat(message.path("notification").path("title").asString()).isNotBlank();
        assertThat(message.path("notification").path("body").asString()).isNotBlank();
        assertThat(message.path("data").path("type").asString()).isEqualTo("TEST");
    }

    @Test
    void removesTheUnregisteredFidAndKeepsAnInstallationAfterTemporaryFailure() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        reset(sse);
        doThrow(fcmFailure(MessagingErrorCode.UNAVAILABLE, ErrorCode.UNAVAILABLE))
                .when(firebase).send(any(Message.class));

        sendTest(ownerBearer, INSTALLATION_ID).andExpect(status().isServiceUnavailable());
        assertThat(installations).containsKey(INSTALLATION_ID);
        verifyNoInteractions(sse);

        doThrow(fcmFailure(MessagingErrorCode.UNREGISTERED, ErrorCode.NOT_FOUND))
                .when(firebase).send(any(Message.class));
        sendTest(ownerBearer, INSTALLATION_ID).andExpect(status().isNotFound());
        assertThat(installations).isEmpty();
        verify(repository).deleteOwnedWithFid(INSTALLATION_ID, OWNER_ID, FID);
        verify(sse).broadcast(PushInstallationChangeNotifier.PUSH_INSTALLATIONS_CHANGED, "changed");
    }

    @Test
    void preservesTheRefreshedFidWhenAnOlderSendReturnsUnregistered() throws Exception {
        register(ownerBearer, INSTALLATION_ID, FID, "ANDROID");
        when(firebase.send(any(Message.class))).thenAnswer(call -> {
            storeInstallation(INSTALLATION_ID, REFRESHED_FID, OWNER_ID, Platform.ANDROID);
            throw fcmFailure(MessagingErrorCode.UNREGISTERED, ErrorCode.NOT_FOUND);
        });

        sendTest(ownerBearer, INSTALLATION_ID).andExpect(status().isNotFound());
        assertThat(installations.get(INSTALLATION_ID).getFid()).isEqualTo(REFRESHED_FID);
        verify(repository).deleteOwnedWithFid(INSTALLATION_ID, OWNER_ID, FID);
    }

    @Test
    void doesNotExposeTheTestRouteWithoutTheLocalProfile() throws Exception {
        try (var production = startApp()) {
            MockMvc productionMvc = mockMvc(production);
            productionMvc.perform(post(TEST_PATH, INSTALLATION_ID).header(HttpHeaders.AUTHORIZATION, ownerBearer))
                    .andExpect(status().isNotFound());
            productionMvc.perform(post(ADMIN_TEST_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                    .andExpect(status().isNotFound());
            productionMvc.perform(get(ADMIN_TARGETS_PATH).header(HttpHeaders.AUTHORIZATION, adminBearer))
                    .andExpect(status().isNotFound());
            verifyNoInteractions(production.getBean(FirebaseMessaging.class));
        }
    }

    @Test
    void canRegisterAndRemoveWhenFirebaseIsNotConfigured() throws Exception {
        try (var noFirebaseApp = startApp("local", "no-firebase")) {
            MockMvc noFirebaseMvc = mockMvc(noFirebaseApp);
            var noFirebaseMembers = noFirebaseApp.getBean(MemberRepository.class);
            var noFirebaseRepository = noFirebaseApp.getBean(PushInstallationRepository.class);
            when(noFirebaseMembers.findByMemberIdForUpdate(OWNER_ID)).thenReturn(Optional.of(activeMember(OWNER_ID)));
            when(noFirebaseRepository.findByInstallationIdAndMemberId(INSTALLATION_ID, OWNER_ID)).thenReturn(
                    Optional.of(PushInstallationEntity.builder().installationId(INSTALLATION_ID)
                            .memberId(OWNER_ID).fid(FID).platform(Platform.ANDROID).build()));

            noFirebaseMvc.perform(registration(INSTALLATION_ID, FID, "ANDROID")
                    .header(HttpHeaders.AUTHORIZATION, ownerBearer)).andExpect(status().isNoContent());
            noFirebaseMvc.perform(post(TEST_PATH, INSTALLATION_ID).header(HttpHeaders.AUTHORIZATION, ownerBearer))
                    .andExpect(status().isServiceUnavailable());
            noFirebaseMvc.perform(delete(PATH, INSTALLATION_ID).param("confirm", "true")
                    .header(HttpHeaders.AUTHORIZATION, ownerBearer))
                    .andExpect(status().isNoContent());
            verify(noFirebaseRepository).deleteOwned(INSTALLATION_ID, OWNER_ID);
        }
    }

    private void storeInstallation(UUID id, String fid, Long memberId, Platform platform) {
        installations.put(id, PushInstallationEntity.builder()
                .installationId(id).fid(fid).memberId(memberId).platform(platform).build());
    }

    private void register(String bearer, UUID id, String fid, String platform) throws Exception {
        mvc.perform(registration(id, fid, platform).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    private void remove(String bearer, UUID id) throws Exception {
        mvc.perform(delete(PATH, id).param("confirm", "true").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    private ResultActions sendTest(String bearer, UUID id) throws Exception {
        return mvc.perform(post(TEST_PATH, id).header(HttpHeaders.AUTHORIZATION, bearer));
    }

    private static MockHttpServletRequestBuilder registration(UUID id, String fid, String platform) {
        return put(PATH, id).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"fid":"%s","platform":"%s"}
                        """.formatted(fid, platform));
    }

    private static String bearer(JwtProvider jwt, long id, String role) {
        return "Bearer " + jwt.createToken(id, role);
    }

    private static MemberEntity activeMember(long id) {
        return MemberEntity.builder().memberId(id).status(MemberStatus.ACTIVE).build();
    }

    private static FirebaseMessagingException fcmFailure(MessagingErrorCode messagingCode, ErrorCode errorCode) {
        var failure = mock(FirebaseMessagingException.class);
        when(failure.getMessagingErrorCode()).thenReturn(messagingCode);
        when(failure.getErrorCode()).thenReturn(errorCode);
        return failure;
    }

    private static AnnotationConfigWebApplicationContext startApp(String... profiles) {
        var app = new AnnotationConfigWebApplicationContext();
        app.setServletContext(new MockServletContext());
        app.getEnvironment().setActiveProfiles(profiles);
        app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test-jwt", Map.of(
                "jwt.secret", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "jwt.expiration-ms", "300000",
                "app.push.firebase.project-id", "", "TEST_PUSH_INSTALLATION_ID",
                List.of(profiles).contains("no-target") ? "" : INSTALLATION_ID.toString())));
        app.register(TestApplication.class);
        if (app.getEnvironment().matchesProfiles("no-firebase")) {
            app.register(FirebasePushConfig.class);
        }
        app.refresh();
        return app;
    }

    private static MockMvc mockMvc(AnnotationConfigWebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @EnableWebMvc
    @EnableWebSecurity
    @Import({MemberPushInstallationController.class, LocalPushTestController.class, MemberPushInstallationService.class,
            PushInstallationChangeNotifier.class,
            FirebasePushSender.class, SecurityConfig.class, JwtProvider.class, GlobalExceptionHandler.class,
            MemberController.class, MemberService.class, AccessChecker.class})
    static class TestApplication {
        @Bean
        PushInstallationRepository pushInstallationRepository() {
            return mock(PushInstallationRepository.class);
        }

        @Bean
        MemberRepository memberRepository() {
            return mock(MemberRepository.class);
        }

        @Bean
        RegisterRepository registerRepository() {
            return mock(RegisterRepository.class);
        }

        @Bean
        AdminRepository adminRepository() {
            return mock(AdminRepository.class);
        }

        @Bean
        SseService sseService() {
            return mock(SseService.class);
        }

        @Bean
        @Profile("!no-firebase")
        FirebaseMessaging firebaseMessaging() {
            return mock(FirebaseMessaging.class);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }
    }
}
