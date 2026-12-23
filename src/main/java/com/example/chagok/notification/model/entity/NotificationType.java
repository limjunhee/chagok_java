package com.example.chagok.notification.model.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 알림 종류 (label: 화면 토스트에 "{label} 관련 알림이 도착했습니다."로 표시)
@Getter
@RequiredArgsConstructor
public enum NotificationType {
    TEST("테스트"),
    UNREGISTERED_ENTRY("미등록 차량"), // 5단계에서 사용
    NEEDS_CHECK("확인 필요"); // 5단계에서 사용

    private final String label;
}