package com.example.chagok.chatbot.controller;

import com.example.chagok.chatbot.service.ChatbotService;
import com.example.chagok.chatbot.service.MemberChatContextService;
import com.example.chagok.chatbot.service.MemberParkingStatusService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.node.ObjectNode;

// 회원 챗봇 (차곡 앱): 질문 / 새 채팅 / 보관함(대화방 목록) / 대화방 조회·삭제 / 특정 질문 삭제
// 대화방은 로그인한 회원 ID로만 찾으므로 다른 회원의 대화에는 접근할 수 없다.
@RestController
@RequiredArgsConstructor
@RequestMapping("/chatbot/user")
public class MemberChatbotController {
    private final ChatbotService chatbot;
    private final MemberParkingStatusService parkingStatus;
    private final MemberChatContextService memberContext;
    private final MemberRepository members;

    // roomId 를 비우면 새 채팅(새 대화방)으로 시작한다.
    public record Question(String message, String roomId) {}

    // 질문 보내기: { message, roomId? } → { answer, roomId }
    @PostMapping
    public ObjectNode ask(@AuthenticationPrincipal LoginUser user, @RequestBody Question question) {
        Long memberId = activeMemberId(user);
        // 실시간 주차 현황과 내 차량·지금 요금은 질문할 때마다 새로 집계해 챗봇의 조회 도구에 넘긴다.
        return chatbot.memberChat(memberId, question.roomId(), question.message(),
                parkingStatus.snapshot(), memberContext.snapshot(user));
    }

    // 보관함: 내 대화방 목록 (최근 순)
    @GetMapping("/rooms")
    public ObjectNode rooms(@AuthenticationPrincipal LoginUser user) {
        return chatbot.memberRooms(activeMemberId(user));
    }

    // 대화방 하나의 대화 기록
    @GetMapping("/rooms/{roomId}")
    public ObjectNode room(@AuthenticationPrincipal LoginUser user, @PathVariable("roomId") String roomId) {
        return chatbot.memberRoom(activeMemberId(user), roomId);
    }

    // 대화방 전체 삭제 (성공 시 204)
    @DeleteMapping("/rooms/{roomId}")
    public ResponseEntity<Void> deleteRoom(@AuthenticationPrincipal LoginUser user, @PathVariable("roomId") String roomId) {
        chatbot.deleteMemberRoom(activeMemberId(user), roomId);
        return ResponseEntity.noContent().build();
    }

    // 특정 질문과 그 답변만 삭제 (성공 시 204)
    @DeleteMapping("/rooms/{roomId}/messages/{messageId}")
    public ResponseEntity<Void> deleteMessage(@AuthenticationPrincipal LoginUser user,
            @PathVariable("roomId") String roomId, @PathVariable("messageId") String messageId) {
        chatbot.deleteMemberMessage(activeMemberId(user), roomId, messageId);
        return ResponseEntity.noContent().build();
    }

    private Long activeMemberId(LoginUser user) {
        if (user == null || !user.isMember() || members.findById(user.id())
                .filter(m -> m.getStatus() == MemberStatus.ACTIVE).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "활성 회원만 이용할 수 있습니다.");
        }
        return user.id();
    }
}
