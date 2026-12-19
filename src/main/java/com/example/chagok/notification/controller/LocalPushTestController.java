package com.example.chagok.notification.controller;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.model.dto.LocalPushTestRequest;
import com.example.chagok.notification.model.dto.LocalPushTestTargetsResponse;
import com.example.chagok.notification.service.MemberPushInstallationService;

@Profile("local")
@RestController
public class LocalPushTestController {

    private final MemberPushInstallationService memberPushInstallationService;
    private final String testPushInstallationId;

    public LocalPushTestController(MemberPushInstallationService memberPushInstallationService,
            @Value("${TEST_PUSH_INSTALLATION_ID:}") String testPushInstallationId) {
        this.memberPushInstallationService = memberPushInstallationService;
        this.testPushInstallationId = testPushInstallationId;
    }

    @PostMapping("/api/admin/push/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendAdminTest(@RequestBody(required = false) LocalPushTestRequest request) {
        // 화면에서 고른 기기가 환경 변수보다 우선합니다. 따라서 .env가 비어 있어도 발송할 수 있습니다.
        // 기존 본문 없는 요청은 TEST_PUSH_INSTALLATION_ID를 사용하도록 호환성을 유지합니다.
        UUID installationId = request == null ? configuredInstallationId() : request.installationId();
        if (request != null && installationId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "발송할 기기의 installationId를 선택하세요.");
        }
        if (installationId == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "등록 기기를 선택해 발송하거나 TEST_PUSH_INSTALLATION_ID에 기기 설치 UUID를 설정하세요.");
        }
        memberPushInstallationService.sendAdminTest(installationId);
    }

    @GetMapping("/api/admin/push/test/targets")
    public LocalPushTestTargetsResponse targets() {
        // 읽기 전용 조회입니다. 알림 권한 요청이나 기기 등록은 로그인한 Flutter 앱이 수행합니다.
        return new LocalPushTestTargetsResponse(memberPushInstallationService.isPushEnabled(),
                configuredInstallationId(), memberPushInstallationService.listRecentTestInstallations());
    }

    private UUID configuredInstallationId() {
        try {
            return UUID.fromString(testPushInstallationId.strip());
        } catch (IllegalArgumentException e) {
            // 빈 값/오타 때문에 기기 조회까지 503으로 막지 않습니다. 선택 발송에는 이 설정이 필요 없습니다.
            return null;
        }
    }

    @PostMapping("/api/me/push-installations/{installationId}/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendTest(@AuthenticationPrincipal LoginUser loginUser, @PathVariable("installationId") UUID installationId) {
        memberPushInstallationService.sendTest(loginUser.id(), installationId);
    }
}
