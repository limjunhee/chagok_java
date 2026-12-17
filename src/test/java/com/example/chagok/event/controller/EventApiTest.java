package com.example.chagok.event.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.error.GlobalExceptionHandler;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.event.config.EventConfig;
import com.example.chagok.event.model.EventStatus;
import com.example.chagok.event.model.QueueStatus;
import com.example.chagok.event.repository.EventRepository;
import com.example.chagok.event.repository.InMemoryEventRepository;
import com.example.chagok.event.service.EventService;
import com.example.chagok.event.service.EventStreamService;
import com.example.chagok.event.service.EventWorker;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(20)
class EventApiTest {
    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ConfigurableApplicationContext app;
    private EventRepository repository;
    private EventWorker worker;
    private EventStreamService streams;
    private JwtProvider jwt;
    private String origin;

    @BeforeAll
    void startServer() {
        app = new SpringApplicationBuilder(EventTestApplication.class).run(
                "--server.port=0", "--spring.config.location=optional:classpath:/event-http-test.properties",
                "--spring.main.banner-mode=off", "--logging.level.root=WARN",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "--jwt.expiration-ms=300000",
                "--app.event.process-batch-size=1");
        repository = app.getBean(EventRepository.class);
        worker = app.getBean(EventWorker.class);
        streams = app.getBean(EventStreamService.class);
        jwt = app.getBean(JwtProvider.class);
        origin = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");
    }

    @BeforeEach
    void finishPreviousRound() {
        if (repository.getEvent().status() == EventStatus.OPEN) {
            repository.end();
        }
    }

    @AfterEach
    void closeStreams() {
        streams.closeConnections();
    }

    @AfterAll
    void stopServer() {
        if (app != null) {
            app.close();
        }
    }

    @Test
    void enforcesJwtAndSeparatesAdminAndMemberRoutes() throws Exception {
        assertThat(send("POST", "/api/admin/event/start", null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/admin/event/start", member(1), null).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/api/event/queue", admin(), null).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/api/event", "invalid", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/event", member(999), null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/event", member(4), null).statusCode()).isEqualTo(403);
    }

    @Test
    void startsQueuesOnceAndAutomaticallyEndsWhenLastCouponIsIssued() throws Exception {
        var started = send("POST", "/api/admin/event/start", admin(), "{\"name\":\"테스트\",\"totalQuantity\":2}");
        assertThat(started.statusCode()).isEqualTo(200);
        String eventId = json(started).path("eventId").asString();
        var first = send("POST", "/api/event/queue", member(1), null);
        var duplicate = send("POST", "/api/event/queue", member(1), null);
        assertThat(first.statusCode()).isEqualTo(202);
        assertThat(duplicate.statusCode()).isEqualTo(200);
        assertThat(json(duplicate).path("ticketNumber").asLong()).isEqualTo(json(first).path("ticketNumber").asLong());
        assertThat(send("POST", "/api/event/queue", member(2), null).statusCode()).isEqualTo(202);
        assertThat(send("POST", "/api/event/queue", member(3), null).statusCode()).isEqualTo(202);
        var repeatedStart = send("POST", "/api/admin/event/start", admin(), null);
        assertThat(json(repeatedStart).path("eventId").asString()).isEqualTo(eventId);
        assertThat(json(repeatedStart).path("totalQuantity").asInt()).isEqualTo(2);

        worker.processBatch();
        assertThat(repository.getEvent().issuedQuantity()).isEqualTo(1);
        worker.processBatch();
        var event = json(send("GET", "/api/admin/event", admin(), null));
        assertThat(event.path("status").asString()).isEqualTo("ENDED");
        assertThat(event.path("endReason").asString()).isEqualTo("SOLD_OUT");
        assertThat(event.path("issuedQuantity").asInt()).isEqualTo(2);
        var last = json(send("GET", "/api/event/status", member(3), null));
        assertThat(last.path("status").asString()).isEqualTo("SOLD_OUT");
        assertThat(send("POST", "/api/event/queue", member(5), null).statusCode()).isEqualTo(409);
    }

    @Test
    void validatesStartRequestAndManualEndKeepsIssuedResults() throws Exception {
        assertThat(send("POST", "/api/admin/event/start", admin(), "{\"totalQuantity\":0}").statusCode()).isEqualTo(400);
        send("POST", "/api/admin/event/start", admin(), "{\"totalQuantity\":2}");
        send("POST", "/api/event/queue", member(1), null);
        send("POST", "/api/event/queue", member(2), null);
        worker.processBatch();
        var ended = json(send("POST", "/api/admin/event/end", admin(), null));
        assertThat(ended.path("endReason").asString()).isEqualTo("MANUAL");
        assertThat(json(send("GET", "/api/event/status", member(1), null)).path("status").asString()).isEqualTo("ISSUED");
        assertThat(json(send("GET", "/api/event/status", member(2), null)).path("status").asString()).isEqualTo("EVENT_ENDED");
        assertThat(send("DELETE", "/api/event/queue", member(1), null).statusCode()).isEqualTo(409);
    }

    @Test
    void cancellationAndSseReconnectReturnTheCurrentSnapshotWithoutRemovingTheApplicant() throws Exception {
        send("POST", "/api/admin/event/start", admin(), "{\"totalQuantity\":1}");
        send("POST", "/api/event/queue", member(1), null);
        send("POST", "/api/event/queue", member(2), null);

        var firstConnection = subscribe(member(2));
        assertThat(firstConnection.statusCode()).isEqualTo(200);
        assertThat(firstConnection.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        try (InputStream body = firstConnection.body(); var reader = reader(body)) {
            JsonNode initial = readStatus(reader);
            assertThat(initial.path("status").asString()).isEqualTo("WAITING");
            assertThat(initial.path("position").asInt()).isEqualTo(2);
        }
        assertThat(repository.getStatus(2).status()).isEqualTo(QueueStatus.WAITING);
        assertThat(repository.getEvent().waitingCount()).isEqualTo(2);

        var cancelled = send("DELETE", "/api/event/queue", member(1), null);
        assertThat(json(cancelled).path("status").asString()).isEqualTo("CANCELLED");
        var reconnected = subscribe(member(2));
        try (InputStream body = reconnected.body(); var reader = reader(body)) {
            JsonNode snapshot = readStatus(reader);
            assertThat(snapshot.path("position").asInt()).isEqualTo(1);
            assertThat(snapshot.path("ticketNumber").asLong()).isEqualTo(2);
            worker.processBatch();
            streams.publish();
            JsonNode issued = readStatus(reader);
            assertThat(issued.path("status").asString()).isEqualTo("ISSUED");
            assertThat(issued.path("couponCode").asString()).startsWith("TEST-");
            assertThat(issued.path("event").path("endReason").asString()).isEqualTo("SOLD_OUT");
        }
    }

    private String admin() {
        return jwt.createToken(1L, LoginUser.ROLE_ADMIN);
    }

    private String member(long id) {
        return jwt.createToken(id, LoginUser.ROLE_MEMBER);
    }

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(5));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<InputStream> subscribe(String token) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(origin + "/api/event/stream"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                .header("Accept", "text/event-stream").GET().build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private BufferedReader reader(InputStream stream) {
        return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private JsonNode readStatus(BufferedReader reader) throws Exception {
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data:")) {
                data.append(line.substring(5).stripLeading());
            } else if (line.isEmpty() && !data.isEmpty()) {
                return jsonMapper.readTree(data.toString());
            }
        }
        throw new AssertionError("SSE 상태 이벤트 전에 연결이 종료됐습니다.");
    }

    private JsonNode json(HttpResponse<String> response) {
        return jsonMapper.readTree(response.body());
    }

    // @Configuration을 붙이지 않아 실제 앱의 컴포넌트 스캔에 섞이지 않게 합니다.
    // 이 테스트는 스케줄러를 자동 실행하지 않고 worker/publish를 직접 호출합니다.
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({SecurityConfig.class, JwtProvider.class, GlobalExceptionHandler.class, AccessChecker.class,
            EventConfig.class, InMemoryEventRepository.class, EventService.class, EventStreamService.class,
            EventWorker.class, EventController.class, AdminEventController.class})
    static class EventTestApplication {
        @Bean
        AdminRepository adminRepository() {
            AdminRepository repository = mock(AdminRepository.class);
            when(repository.findById(1L)).thenReturn(Optional.of(mock(AdminEntity.class)));
            return repository;
        }

        @Bean
        MemberRepository memberRepository() {
            MemberRepository repository = mock(MemberRepository.class);
            when(repository.findById(anyLong())).thenAnswer(call -> {
                long id = call.getArgument(0);
                if (id == 999) {
                    return Optional.empty();
                }
                return Optional.of(MemberEntity.builder().memberId(id)
                        .status(id == 4 ? MemberStatus.DORMANT : MemberStatus.ACTIVE).build());
            });
            return repository;
        }
    }
}
