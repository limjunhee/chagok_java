package com.example.chagok.notification.model.entity;

import java.time.LocalDateTime;

import org.springframework.data.annotation.CreatedDate;

import com.example.chagok.BaseTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 관리자 알림 (받는 관리자 1명당 1줄)
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "notification", indexes = @Index(name = "idx_notification_admin", columnList = "admin_id, notification_id"))
public class NotificationEntity extends BaseTime {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notification_id")
    private Long notificationId;

    // 받는 관리자 id (FK로 묶지 않음: 관리자를 삭제할 때 알림 때문에 막히지 않도록)
    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    // 알림이 생긴 지점 id
    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    // 알림 타입
    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 30)
    private NotificationType type;

    // 알림 메시지 본문
    @Column(name = "message", nullable = false, length = 255)
    private String message;

    // 관련 데이터 id (예: 주차기록 id, 없으면 null)
    @Column(name = "related_id")
    private Long relatedId;

    // 읽음 여부, 기본값 = false
    @Column(name = "is_read", nullable = false)
    private boolean read;

    // 알림이 만들어진 시각 (BaseTime에는 updated_at만 있어서 따로 둠)
    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    // 읽음 처리
    public void markRead() {
        this.read = true;
    }
}