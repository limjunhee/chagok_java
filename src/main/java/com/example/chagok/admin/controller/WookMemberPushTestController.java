package com.example.chagok.admin.controller;

import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberPushContextResponse;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberSearchItem;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.SendMemberPushRequest;
import com.example.chagok.admin.service.WookMemberPushTestService;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

@Profile("local")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/wook-push-test")
public class WookMemberPushTestController {

    private final WookMemberPushTestService wookMemberPushTestService;

    @GetMapping(path = "/members", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<MemberSearchItem> searchMembers(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "keyword", required = false) String keyword) {
        return wookMemberPushTestService.searchMembers(loginUser, keyword);
    }

    @GetMapping(path = "/members/{memberId}/context", produces = MediaType.APPLICATION_JSON_VALUE)
    public MemberPushContextResponse getMemberContext(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("memberId") Long memberId) {
        return wookMemberPushTestService.getMemberContext(loginUser, memberId);
    }

    @PostMapping(path = "/send", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendToMemberDevice(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestBody SendMemberPushRequest request) {
        wookMemberPushTestService.sendToMemberDevice(loginUser, request);
    }
}
