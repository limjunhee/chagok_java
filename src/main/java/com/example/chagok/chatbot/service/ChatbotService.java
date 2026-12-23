package com.example.chagok.chatbot.service;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.chatbot.model.dto.ChatbotActionParams;
import com.example.chagok.config.jwt.LoginUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

// 관리자 AI 챗봇 중계
// - React(쿠키 인증) → Spring(관리자 확인) → Python(/chatbot/admin) 으로 질문을 전달합니다.
// - thread_id는 브라우저가 아니라 서버가 로그인한 관리자 ID로 정합니다. (다른 관리자 대화 접근 불가)
// - Python이 제안한 변경 작업(확인 카드)은 여기에서 일회용 actionId로 보관하고,
//   관리자가 [확인]을 누를 때만 ChatbotActionService가 기존 서비스 로직으로 실행합니다.
@Service
public class ChatbotService {

    // Python 도구가 제안할 수 있는 변경 작업 종류 (이 목록 밖의 작업은 받지 않음)
    public static final String CREATE_ZONE = "CREATE_ZONE";
    public static final String UPDATE_MEMBER_GRADE = "UPDATE_MEMBER_GRADE";
    public static final String UPDATE_BRANCH_HOURS = "UPDATE_BRANCH_HOURS";
    public static final String DEACTIVATE_ZONE = "DEACTIVATE_ZONE";
    public static final String DELETE_REGISTER = "DELETE_REGISTER";
    public static final String RESET_CHAT = "RESET_CHAT";

    private static final Map<String, Class<?>> ACTION_PARAMS = Map.of(
            CREATE_ZONE, ChatbotActionParams.CreateZone.class,
            UPDATE_MEMBER_GRADE, ChatbotActionParams.MemberGradeChange.class,
            UPDATE_BRANCH_HOURS, ChatbotActionParams.BranchHours.class,
            DEACTIVATE_ZONE, ChatbotActionParams.ZoneDeactivate.class,
            DELETE_REGISTER, ChatbotActionParams.RegisterDelete.class,
            RESET_CHAT, Object.class);
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/bmp");

    private static final Duration ACTION_TTL = Duration.ofMinutes(10); // 확인 카드 유효 시간
    private static final int MESSAGE_MAX_LENGTH = 1000;
    private static final long IMAGE_MAX_BYTES = 10L * 1024 * 1024;

    private final AccessChecker accessChecker;
    private final JsonMapper jsonMapper;
    private final RestClient chatbotApi;
    private final String internalKey;

    // actionId → 확인 대기 중인 작업 (서버 메모리, 일회용)
    private final Map<String, PendingAction> pendingActions = new ConcurrentHashMap<>();

    public ChatbotService(AccessChecker accessChecker, JsonMapper jsonMapper,
            @Value("${app.chatbot-api.base-url}") String baseUrl,
            @Value("${app.chatbot-api.internal-key:}") String internalKey) {
        this.accessChecker = accessChecker;
        this.jsonMapper = jsonMapper;
        this.internalKey = internalKey == null ? "" : internalKey.trim();
        // uvicorn은 HTTP/2 업그레이드(h2c) 요청을 거부하므로 HTTP/1.1로 고정합니다.
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMinutes(2)); // Gemini 응답 + 도구 호출 시간
        this.chatbotApi = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    // 확인 대기 작업 (params는 실행 시 사용할 값, card는 화면 표시용)
    public record PendingAction(String actionId, Long adminId, String type, JsonNode params, JsonNode card,
            Instant expiresAt) {
    }

    // 관리자 대화의 세션 ID (로그인한 관리자에게만 연결)
    public static String threadId(Long adminId) {
        return "admin-" + adminId;
    }

    // ---------- 회원 챗봇 (대화방별 저장) ----------
    // 대화방 하나 = Python 체크포인트 thread 하나 (member-회원ID-방번호).
    // 회원 ID는 로그인 정보로만 정하므로, 다른 회원의 방번호를 보내도 그 회원의 대화에는 접근할 수 없다.
    private static final java.util.regex.Pattern ROOM_ID = java.util.regex.Pattern.compile("[a-z0-9]{1,32}");
    private static final java.util.regex.Pattern MESSAGE_ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,100}");

    public static String memberThreadId(Long memberId, String roomId) {
        if (roomId == null || !ROOM_ID.matcher(roomId).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대화방 번호가 올바르지 않습니다.");
        }
        return "member-" + memberId + "-" + roomId;
    }

    // 새 채팅의 방번호 (시각 + 임의값, 소문자·숫자)
    private static String newRoomId() {
        return Long.toString(System.currentTimeMillis(), 36)
                + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    }

    // 질문 보내기. roomId 가 없으면 새 채팅(새 대화방)으로 저장한다. → { answer, roomId }
    // parking: 지점·층·구역별 실시간 주차면 집계 (회원 정보 없음)
    // member : 질문한 회원 본인의 등급·등록 차량·주차 중인 차량의 위치와 지금 요금 (MemberChatContextService)
    public ObjectNode memberChat(Long memberId, String roomId, String message, ArrayNode parking, ObjectNode member) {
        if (message == null || message.isBlank() || message.length() > MESSAGE_MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "메시지는 1~1000자로 입력해 주세요.");
        }
        String room = roomId == null || roomId.isBlank() ? newRoomId() : roomId;
        String threadId = memberThreadId(memberId, room);
        ObjectNode body = jsonMapper.createObjectNode().put("contents", message.strip());
        body.set("parking", parking == null ? jsonMapper.createArrayNode() : parking);
        body.set("member", member == null ? jsonMapper.createObjectNode() : member);
        JsonNode reply = callPython(null, spec -> spec.post()
                .uri(uri -> uri.path("/chatbot/user").queryParam("thread_id", threadId).build())
                .contentType(MediaType.APPLICATION_JSON).body(body));
        String answer = reply.path("답변").asString("");
        if (answer.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "챗봇 응답이 비어 있습니다.");
        return jsonMapper.createObjectNode().put("answer", answer).put("roomId", room);
    }

    // 보관함: 내 대화방 목록 (최근 순) → { rooms: [{ roomId, title, lastMessage, questionCount, updatedAt }] }
    public ObjectNode memberRooms(Long memberId) {
        JsonNode reply = callPython(null, spec -> spec.get()
                .uri(uri -> uri.path("/chatbot/user/rooms").queryParam("member_id", memberId).build()));
        ObjectNode result = jsonMapper.createObjectNode();
        ArrayNode rooms = result.putArray("rooms");
        for (JsonNode item : reply.path("대화방목록")) {
            rooms.addObject()
                    .put("roomId", item.path("방번호").asString(""))
                    .put("title", item.path("제목").asString(""))
                    .put("lastMessage", item.path("마지막메세지").asString(""))
                    .put("questionCount", item.path("질문수").asInt(0))
                    .put("updatedAt", item.path("수정시각").asString(""));
        }
        return result;
    }

    // 대화방 하나의 대화 기록 → { roomId, messages: [{ id, role: user|assistant, content }] }
    // id 는 질문의 아이디로, 질문과 그 답변이 같은 값을 가진다. (질문·답변 한 쌍 삭제에 사용)
    public ObjectNode memberRoom(Long memberId, String roomId) {
        String threadId = memberThreadId(memberId, roomId);
        JsonNode reply = callPython(null, spec -> spec.get()
                .uri(uri -> uri.path("/chatbot/user").queryParam("thread_id", threadId).build()));
        ObjectNode result = jsonMapper.createObjectNode().put("roomId", roomId);
        ArrayNode messages = result.putArray("messages");
        for (JsonNode item : reply.path("대화목록")) {
            String content = item.path("내용").asString("");
            if (content.isBlank()) continue;
            messages.addObject()
                    .put("id", item.path("질문아이디").asString(""))
                    .put("role", "user".equals(item.path("역할").asString("")) ? "user" : "assistant")
                    .put("content", content);
        }
        return result;
    }

    // 대화방 전체 삭제
    public void deleteMemberRoom(Long memberId, String roomId) {
        String threadId = memberThreadId(memberId, roomId);
        callPython(null, spec -> spec.delete()
                .uri(uri -> uri.path("/chatbot/user").queryParam("thread_id", threadId).build()));
    }

    // 특정 질문과 그 답변만 삭제
    public void deleteMemberMessage(Long memberId, String roomId, String messageId) {
        String threadId = memberThreadId(memberId, roomId);
        if (messageId == null || !MESSAGE_ID.matcher(messageId).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "삭제할 메시지가 올바르지 않습니다.");
        }
        callPython(null, spec -> spec.delete()
                .uri(uri -> uri.path("/chatbot/user/message")
                        .queryParam("thread_id", threadId).queryParam("message_id", messageId).build()));
    }

    // 1. 질문 전달 → Python 답변 + 확인 카드 등록
    public ObjectNode chat(LoginUser loginUser, String token, String message, MultipartFile image) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        String contents = message == null ? "" : message.trim();
        if (contents.isEmpty() || contents.length() > MESSAGE_MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "메시지는 1~" + MESSAGE_MAX_LENGTH + "자여야 합니다.");
        }
        ObjectNode body = jsonMapper.createObjectNode();
        body.put("contents", contents);
        if (image != null && !image.isEmpty()) {
            if (image.getSize() > IMAGE_MAX_BYTES) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이미지는 10MB 이하만 첨부할 수 있습니다.");
            }
            if (image.getContentType() == null || !IMAGE_TYPES.contains(image.getContentType())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "JPG, PNG, WEBP, BMP 이미지만 첨부할 수 있습니다.");
            }
            try {
                body.put("image_base64", Base64.getEncoder().encodeToString(image.getBytes()));
            } catch (IOException exception) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "첨부 이미지를 읽을 수 없습니다.", exception);
            }
            body.put("image_name", image.getOriginalFilename() == null ? "image" : image.getOriginalFilename());
        }

        JsonNode reply = callPython(token, spec -> spec.post()
                .uri(uri -> uri.path("/chatbot/admin").queryParam("thread_id", threadId(admin.getAdminId())).build())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body));

        ObjectNode result = jsonMapper.createObjectNode();
        result.put("answer", reply.path("답변").asString(""));
        result.set("tables", reply.path("tables").isArray() ? reply.get("tables") : jsonMapper.createArrayNode());
        String navigate = reply.path("navigate").asString("");
        if (navigate.startsWith("/") && !navigate.startsWith("//")) {
            result.put("navigate", navigate);
        }
        ArrayNode actions = result.putArray("actions");
        if (reply.path("actions").isArray()) {
            for (JsonNode proposal : reply.get("actions")) {
                PendingAction action = register(admin.getAdminId(), proposal);
                ObjectNode view = actions.addObject();
                view.put("actionId", action.actionId());
                view.put("type", action.type());
                view.set("card", action.card());
                view.put("expiresAt", action.expiresAt().toString());
            }
        }
        return result;
    }

    // 2. 대화 기록 조회 (본인 대화만)
    public ObjectNode history(LoginUser loginUser, String token) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        JsonNode reply = callPython(token, spec -> spec.get()
                .uri(uri -> uri.path("/chatbot/admin").queryParam("thread_id", threadId(admin.getAdminId())).build()));
        ObjectNode result = jsonMapper.createObjectNode();
        ArrayNode messages = result.putArray("messages");
        for (JsonNode item : reply.path("대화목록")) {
            ObjectNode message = messages.addObject();
            String role = item.path("역할").asString("");
            message.put("role", Set.of("user", "system").contains(role) ? role : "assistant");
            message.put("content", item.path("내용").asString(""));
        }
        return result;
    }

    // 3. 대화 기록 삭제 (본인 대화만) + 확인 대기 카드도 모두 무효화
    public void deleteHistory(LoginUser loginUser, String token) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        pendingActions.values().removeIf(action -> action.adminId().equals(admin.getAdminId()));
        callPython(token, spec -> spec.delete()
                .uri(uri -> uri.path("/chatbot/admin").queryParam("thread_id", threadId(admin.getAdminId())).build()));
    }

    // 확인 버튼: 작업을 꺼내면서 바로 지웁니다. (중복 클릭·재실행 방지, 본인 작업만, 만료 확인)
    public PendingAction take(LoginUser loginUser, String actionId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        removeExpired();
        PendingAction action = actionId == null ? null : pendingActions.get(actionId);
        if (action == null || !action.adminId().equals(admin.getAdminId())
                || !pendingActions.remove(actionId, action)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리되었거나 만료된 확인 요청입니다. 다시 요청해 주세요.");
        }
        return action;
    }

    // 취소 버튼: 실행하지 않고 지웁니다.
    public PendingAction cancel(LoginUser loginUser, String actionId) {
        return take(loginUser, actionId);
    }

    // 확인·취소 결과를 Python 대화 상태에도 남깁니다. (다음 질문에서 "이미 처리됨"을 알 수 있도록)
    // 기록 실패는 실제 처리 결과에 영향을 주지 않습니다.
    public void recordNote(LoginUser loginUser, String token, String text) {
        try {
            ObjectNode body = jsonMapper.createObjectNode();
            body.put("contents", text);
            callPython(token, spec -> spec.post()
                    .uri(uri -> uri.path("/chatbot/admin/note")
                            .queryParam("thread_id", threadId(loginUser.id())).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body));
        } catch (ResponseStatusException ignored) {
            // 대화 기록 보조 기능이므로 무시
        }
    }

    // Python 제안을 검증해 확인 대기 작업으로 등록합니다.
    private PendingAction register(Long adminId, JsonNode proposal) {
        String type = proposal.path("type").asString("");
        Class<?> paramsType = ACTION_PARAMS.get(type);
        if (paramsType == null || !proposal.path("card").isObject()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "챗봇이 지원하지 않는 작업을 제안했습니다.");
        }
        JsonNode params = proposal.path("params").isObject() ? proposal.get("params") : jsonMapper.createObjectNode();
        try {
            jsonMapper.treeToValue(params, paramsType); // 형식 검증 (실행 때 다시 변환)
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "챗봇이 보낸 작업 값의 형식이 올바르지 않습니다.", exception);
        }
        // 같은 관리자의 같은 종류 대기 작업은 최신 것만 남깁니다. (오래된 카드 재실행 방지)
        pendingActions.values().removeIf(action -> action.adminId().equals(adminId) && action.type().equals(type));
        PendingAction action = new PendingAction(UUID.randomUUID().toString(), adminId, type, params,
                proposal.get("card"), Instant.now().plus(ACTION_TTL));
        pendingActions.put(action.actionId(), action);
        return action;
    }

    private void removeExpired() {
        Instant now = Instant.now();
        pendingActions.values().removeIf(action -> action.expiresAt().isBefore(now));
    }

    // Python 챗봇 서버 호출 공통 처리 (내부 키 + 관리자 토큰 전달, 오류 변환)
    private JsonNode callPython(String token,
            java.util.function.Function<RestClient, RestClient.RequestHeadersSpec<?>> request) {
        if (internalKey.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "챗봇 내부 키(CHATBOT_INTERNAL_KEY)가 설정되지 않았습니다.");
        }
        Consumer<HttpHeaders> headers = h -> {
            h.set("X-Chatbot-Key", internalKey);
            if (token != null && !token.isBlank()) {
                h.setBearerAuth(token); // Python 도구가 기존 Spring API를 같은 관리자 권한으로 호출
            }
        };
        try {
            JsonNode body = request.apply(chatbotApi).headers(headers).retrieve().body(JsonNode.class);
            return body == null ? jsonMapper.createObjectNode() : body;
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 401 || status == 403) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "챗봇 서버 인증 설정(CHATBOT_INTERNAL_KEY)이 일치하지 않습니다.", exception);
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "챗봇 서버가 오류를 반환했습니다. " + detail(exception), exception);
        } catch (ResourceAccessException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "챗봇 서버에 연결할 수 없거나 응답 시간이 초과됐습니다.", exception);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "챗봇 응답을 처리할 수 없습니다.", exception);
        }
    }

    // FastAPI 오류 본문 {"detail": "..."} 에서 안내 문구만 꺼냅니다.
    private String detail(RestClientResponseException exception) {
        try {
            JsonNode body = jsonMapper.readTree(exception.getResponseBodyAsString());
            return body.path("detail").isString() ? body.get("detail").asString() : "";
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    public <T> T params(PendingAction action, Class<T> type) {
        return jsonMapper.treeToValue(action.params(), type);
    }
}
