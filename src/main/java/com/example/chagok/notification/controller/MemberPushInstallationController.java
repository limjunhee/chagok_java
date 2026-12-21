package com.example.chagok.notification.controller;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.model.dto.PushInstallationRequest;
import com.example.chagok.notification.service.MemberPushInstallationService;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/me/push-installations")
@RequiredArgsConstructor
public class MemberPushInstallationController {

    private final MemberPushInstallationService memberPushInstallationService;

    @PutMapping("/{installationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void register(@AuthenticationPrincipal LoginUser loginUser, @PathVariable("installationId") UUID installationId,
                         @RequestBody PushInstallationRequest request) {
        memberPushInstallationService.register(loginUser.id(), installationId, request);
    }

    @DeleteMapping("/{installationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@AuthenticationPrincipal LoginUser loginUser, @PathVariable("installationId") UUID installationId,
                           @RequestParam(name = "confirm", defaultValue = "false") boolean confirm) {
        // 예전 앱의 로그아웃 DELETE는 confirm이 없으므로 등록을 보존합니다.
        // 사용자가 명시적으로 기기 연결 해제를 선택한 경우에만 ?confirm=true로 삭제합니다.
        memberPushInstallationService.unregister(loginUser.id(), installationId, confirm);
    }
}
