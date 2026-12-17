package com.example.chagok.chatbot.controller;

import com.example.chagok.chatbot.service.ChatbotActionService;
import com.example.chagok.chatbot.service.ChatbotActionService.ActionResult;
import com.example.chagok.chatbot.service.ChatbotService;
import com.example.chagok.chatbot.service.ChatbotService.PendingAction;
import com.example.chagok.config.jwt.AuthCookie;
import com.example.chagok.config.jwt.LoginUser;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;
import tools.jackson.databind.node.ObjectNode;

// 관리자 AI 챗봇 중계 API (관리자 전용: SecurityConfig "/chatbot/**")
// React는 기존처럼 쿠키로 인증하고, Spring이 Python 챗봇 서버에 대신 전달합니다.
@RestController
@RequiredArgsConstructor
@RequestMapping("/chatbot/admin")
public class ChatbotController {

    private final ChatbotService chatbotService;
    private final ChatbotActionService chatbotActionService;

    // 질문 보내기 (form-data 또는 x-www-form-urlencoded: message, file(선택: 주차면 이미지))
    // 응답: { answer, tables, navigate, actions: [{ actionId, type, card, expiresAt }] }
    @PostMapping(consumes = { MediaType.MULTIPART_FORM_DATA_VALUE, MediaType.APPLICATION_FORM_URLENCODED_VALUE })
    public ObjectNode chat(@AuthenticationPrincipal LoginUser loginUser, HttpServletRequest request,
            @RequestParam("message") String message,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        return chatbotService.chat(loginUser, token(request), message, file);
    }

    // 내 대화 기록 조회: { messages: [{ role, content }] }
    @GetMapping
    public ObjectNode history(@AuthenticationPrincipal LoginUser loginUser, HttpServletRequest request) {
        return chatbotService.history(loginUser, token(request));
    }

    // 내 대화 기록 삭제 (화면에서 확인 후 호출, 성공 시 204)
    @DeleteMapping
    public ResponseEntity<Void> deleteHistory(@AuthenticationPrincipal LoginUser loginUser, HttpServletRequest request) {
        chatbotService.deleteHistory(loginUser, token(request));
        return ResponseEntity.noContent().build();
    }

    // 확인 카드 실행: { actionId } → { type, message, refresh }
    // 실제 처리에 성공한 경우에만 200을 돌려줍니다.
    @PostMapping("/confirm")
    public ActionResult confirm(@AuthenticationPrincipal LoginUser loginUser, HttpServletRequest request,
            @RequestBody ActionRequest body) {
        String token = token(request);
        PendingAction action = chatbotService.take(loginUser, body.actionId()); // 일회용: 꺼내는 순간 삭제
        if (ChatbotService.RESET_CHAT.equals(action.type())) {
            chatbotService.deleteHistory(loginUser, token); // 삭제 후에는 대화 상태에 아무것도 다시 남기지 않음
            return new ActionResult(action.type(), "대화 기록을 삭제했습니다.", "chat");
        }
        try {
            ActionResult result = chatbotActionService.execute(loginUser, action);
            chatbotService.recordNote(loginUser, token, "[시스템 기록] 관리자 확인 후 처리 완료: " + result.message());
            return result;
        } catch (ResponseStatusException exception) {
            chatbotService.recordNote(loginUser, token, "[시스템 기록] 관리자 확인 후 처리 실패: " + exception.getReason());
            throw exception;
        }
    }

    // 확인 카드 취소: 아무것도 변경하지 않고 카드만 무효화
    @PostMapping("/cancel")
    public ActionResult cancel(@AuthenticationPrincipal LoginUser loginUser, HttpServletRequest request,
            @RequestBody ActionRequest body) {
        PendingAction action = chatbotService.cancel(loginUser, body.actionId());
        if (!ChatbotService.RESET_CHAT.equals(action.type())) {
            chatbotService.recordNote(loginUser, token(request), "[시스템 기록] 관리자가 변경 요청을 취소했습니다. 데이터는 변경되지 않았습니다.");
        }
        return new ActionResult(action.type(), "요청을 취소했습니다. 데이터는 변경되지 않았습니다.", null);
    }

    public record ActionRequest(String actionId) {
    }

    // JwtFilter와 같은 기준으로 토큰을 꺼냅니다. (헤더 우선, 없으면 관리자 웹 쿠키)
    // 토큰은 Python 서버까지만 전달되고 Gemini에는 전달되지 않습니다.
    private String token(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return authorization.substring(7).trim();
        }
        Cookie cookie = WebUtils.getCookie(request, AuthCookie.NAME);
        return cookie == null ? null : cookie.getValue();
    }
}
