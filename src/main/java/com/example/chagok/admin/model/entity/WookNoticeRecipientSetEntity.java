package com.example.chagok.admin.model.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "wook_notice_recipient_set")
public class WookNoticeRecipientSetEntity {

    @Id
    @Column(name = "recipient_set_id", nullable = false, length = 36)
    private String recipientSetId;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "selection_mode", nullable = false, length = 20)
    private String selectionMode;

    @Column(name = "filter_keyword", length = 100)
    private String filterKeyword;

    @Column(name = "selected_member_count", nullable = false)
    private int selectedMemberCount;

    @Column(name = "target_device_count", nullable = false)
    private int targetDeviceCount;

    @Column(name = "no_device_member_count", nullable = false)
    private int noDeviceMemberCount;

    @Column(name = "snapshot_json", nullable = false, columnDefinition = "TEXT")
    private String snapshotJson;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
