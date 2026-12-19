package com.example.chagok.notification.controller;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.model.dto.NotificationDto;
import com.example.chagok.notification.model.dto.NotificationListDto;
import com.example.chagok.notification.service.NotificationService;

import lombok.RequiredArgsConstructor;

// 관리자 알림
@RestController
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    // 실시간 알림 연결 (응답이 끝나지 않고 계속 열려 있음)
    // 받는 이벤트: connect(연결 직후 1번), notification(알림 1건),
    // parking(주차 현황 변경), push-installations-changed(푸시 대상 목록 변경)
    @GetMapping(value = "/subscribe_notification", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter subscribe(@AuthenticationPrincipal LoginUser loginUser) {
        return notificationService.subscribe(loginUser);
    }

    // 내 알림 목록 (최근 50개) + 안 읽은 개수
    @GetMapping("/get_notificationAll")
    public NotificationListDto getNotificationAll(@AuthenticationPrincipal LoginUser loginUser) {
        return notificationService.getNotificationAll(loginUser);
    }

    // 알림 하나 읽음
    @PatchMapping("/patch_notificationRead")
    public NotificationDto readNotification(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("notificationId") Long notificationId) {
        return notificationService.readNotification(loginUser, notificationId);
    }

    // 내 알림 모두 읽음
    @PatchMapping("/patch_notificationReadAll")
    public void readNotificationAll(@AuthenticationPrincipal LoginUser loginUser) {
        notificationService.readNotificationAll(loginUser);
    }

    // 테스트 알림 보내기 (내 지점 관리자 모두에게)
    @PostMapping("/post_testNotification")
    public void sendTestNotification(@AuthenticationPrincipal LoginUser loginUser) {
        notificationService.sendTestNotification(loginUser);
    }
}
