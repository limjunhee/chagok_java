package com.example.chagok.admin.model.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "wook_notice_send_job", uniqueConstraints = @UniqueConstraint(
        name = "uk_wook_notice_send_admin_request", columnNames = {"admin_id", "request_id"}))
public class WookNoticeSendJobEntity {

    @Id
    @Column(name = "send_id", nullable = false, length = 36)
    private String sendId;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "request_id", nullable = false, length = 36)
    private String requestId;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "recipient_set_id", nullable = false, length = 36)
    private String recipientSetId;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "body", nullable = false, length = 500)
    private String body;

    @Column(name = "state", nullable = false, length = 20)
    private String state;

    @Column(name = "selected_member_count", nullable = false)
    private int selectedMemberCount;

    @Column(name = "target_device_count", nullable = false)
    private int targetDeviceCount;

    @Column(name = "accepted_device_count", nullable = false)
    private int acceptedDeviceCount;

    @Column(name = "failed_device_count", nullable = false)
    private int failedDeviceCount;

    @Column(name = "skipped_device_count", nullable = false)
    private int skippedDeviceCount;

    @Column(name = "unknown_device_count", nullable = false)
    private int unknownDeviceCount;

    @Column(name = "no_device_member_count", nullable = false)
    private int noDeviceMemberCount;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;
}
