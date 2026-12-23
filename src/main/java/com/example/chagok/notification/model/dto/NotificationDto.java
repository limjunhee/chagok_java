package com.example.chagok.notification.model.dto;

import java.time.LocalDateTime;

import com.example.chagok.notification.model.entity.NotificationEntity;
import com.example.chagok.notification.model.entity.NotificationType;

// 알림 한 건 (응답 전용)
public record NotificationDto(
        Long notificationId,
        NotificationType type,
        String typeLabel, // 화면 표시용 이름 (예: "테스트")
        String message,
        Long relatedId,
        boolean read,
        LocalDateTime createdAt) {

    // entity -> dto 변환
    public static NotificationDto from(NotificationEntity entity) {
        return new NotificationDto(
                entity.getNotificationId(),
                entity.getType(),
                entity.getType().getLabel(),
                entity.getMessage(),
                entity.getRelatedId(),
                entity.isRead(),
                entity.getCreatedAt());
    }

    // dto -> entity 변환은 필요 없다(알림은 서버가 스스로 만들고, 화면이 알림을 만들어서 보낼 이유가 없으므로)
}