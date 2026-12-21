package com.example.chagok.chatbot.controller;

import com.example.chagok.chatbot.service.ChatbotService;
import com.example.chagok.chatbot.service.MemberParkingStatusService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/chatbot/user")
public class MemberChatbotController {
    private final ChatbotService chatbot;
    private final MemberParkingStatusService parkingStatus;
    private final MemberRepository members;
    // history: 같은 화면에서 주고받은 최근 대화 (후속 질문의 맥락용, 선택)
    public record Question(String message, List<ChatbotService.Turn> history) {}

    @PostMapping
    public ObjectNode ask(@AuthenticationPrincipal LoginUser user, @RequestBody Question question) {
        if (user == null || !user.isMember() || members.findById(user.id())
                .filter(m -> m.getStatus() == MemberStatus.ACTIVE).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "활성 회원만 이용할 수 있습니다.");
        }
        // 실시간 주차 현황은 질문할 때마다 새로 집계해 챗봇의 조회 도구에 넘긴다.
        return chatbot.memberChat(question.message(), question.history(), parkingStatus.snapshot());
    }
}
