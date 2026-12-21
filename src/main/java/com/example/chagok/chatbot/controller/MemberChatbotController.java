package com.example.chagok.chatbot.controller;

import com.example.chagok.chatbot.service.ChatbotService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.node.ObjectNode;

@RestController
@RequiredArgsConstructor
@RequestMapping("/chatbot/user")
public class MemberChatbotController {
    private final ChatbotService chatbot;
    private final MemberRepository members;
    public record Question(String message) {}

    @PostMapping
    public ObjectNode ask(@AuthenticationPrincipal LoginUser user, @RequestBody Question question) {
        if (user == null || !user.isMember() || members.findById(user.id())
                .filter(m -> m.getStatus() == MemberStatus.ACTIVE).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "활성 회원만 이용할 수 있습니다.");
        }
        return chatbot.memberChat(question.message());
    }
}
