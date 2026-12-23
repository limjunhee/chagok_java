package com.example.chagok.notification.model.dto;

import java.util.List;

// 알림 목록 응답 (응답 전용)
// 알림 단일 말고 목록 응답용 (최근 50개 + 안 읽은 개수)
// unreadCount는 목록(최근 50개)과 상관없이 전체 안 읽은 개수 → 종 아이콘 배지에 사용
public record NotificationListDto(
        long unreadCount,
        List<NotificationDto> notifications) {
}