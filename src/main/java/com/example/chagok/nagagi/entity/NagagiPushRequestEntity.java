package com.example.chagok.nagagi.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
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
@Table(
        name = "nagagi_push_request",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_nagagi_push_request_record_snapshot",
                columnNames = {"record_id", "snapshot_id"}))
public class NagagiPushRequestEntity {

    public static final String STATUS_NOT_REQUIRED = "NOT_REQUIRED";
    public static final String STATUS_NO_MEMBER = "NO_MEMBER";
    public static final String STATUS_NO_DEVICE = "NO_DEVICE";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "push_request_id")
    private Long pushRequestId;

    @Column(name = "record_id", nullable = false)
    private Long recordId;

    @Column(name = "snapshot_id", nullable = false)
    private Long snapshotId;

    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "amount_due_at_request", nullable = false)
    private int amountDueAtRequest;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Builder.Default
    @Column(name = "total_devices", nullable = false)
    private int totalDevices = 0;

    @Builder.Default
    @Column(name = "accepted_devices", nullable = false)
    private int acceptedDevices = 0;

    @Builder.Default
    @Column(name = "failed_devices", nullable = false)
    private int failedDevices = 0;

    @Builder.Default
    @Column(name = "unknown_devices", nullable = false)
    private int unknownDevices = 0;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;
}
