package com.example.chagok.nagagi.entity;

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
@Table(
        name = "nagagi_session",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_nagagi_session_owner_request",
                columnNames = {"admin_id", "branch_id", "request_id"}))
public class NagagiSessionEntity {

    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELED = "CANCELED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    @Id
    @Column(name = "session_id", length = 36)
    private String sessionId;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "request_id", nullable = false, length = 64)
    private String requestId;

    @Column(name = "analysis_status", nullable = false, length = 20)
    private String analysisStatus;

    @Builder.Default
    @Column(name = "progress", nullable = false)
    private int progress = 0;

    @Builder.Default
    @Column(name = "last_seq", nullable = false)
    private long lastSeq = 0L;

    @Column(name = "media_path", length = 500)
    private String mediaPath;

    @Column(name = "media_content_type", length = 100)
    private String mediaContentType;

    @Column(name = "media_size_bytes")
    private Long mediaSizeBytes;

    @Column(name = "media_expires_at")
    private LocalDateTime mediaExpiresAt;

    @Column(name = "error_code", length = 80)
    private String errorCode;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    public boolean isTerminal() {
        return STATUS_COMPLETED.equals(analysisStatus)
                || STATUS_FAILED.equals(analysisStatus)
                || STATUS_CANCELED.equals(analysisStatus)
                || STATUS_EXPIRED.equals(analysisStatus);
    }
}
