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
import lombok.Setter;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "wook_exit_session")
public class WookExitSessionEntity {

    public static final String STATUS_VALIDATING = "VALIDATING";
    public static final String STATUS_ANALYZING = "ANALYZING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELED = "CANCELED";

    @Id
    @Column(name = "session_id", length = 36)
    private String sessionId;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "floor_id", nullable = false)
    private Long floorId;

    @Column(name = "zone_id", nullable = false)
    private Long zoneId;

    @Column(name = "zone_name", nullable = false, length = 10)
    private String zoneName;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "initial_snapshot_json", nullable = false, columnDefinition = "TEXT")
    private String initialSnapshotJson;

    @Column(name = "vehicles_json", columnDefinition = "TEXT")
    private String vehiclesJson;

    @Builder.Default
    @Column(name = "processed_frames", nullable = false)
    private int processedFrames = 0;

    @Column(name = "total_frames")
    private Integer totalFrames;

    @Column(name = "processed_until_ms")
    private Long processedUntilMs;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Builder.Default
    @Column(name = "last_event_seq", nullable = false)
    private long lastEventSeq = 0L;

    @Column(name = "error_code", length = 80)
    private String errorCode;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "media_path", length = 500)
    private String mediaPath;

    @Column(name = "media_content_type", length = 100)
    private String mediaContentType;

    @Column(name = "media_size_bytes")
    private Long mediaSizeBytes;

    @Column(name = "timeline_path", length = 500)
    private String timelinePath;

    @Column(name = "timeline_size_bytes")
    private Long timelineSizeBytes;

    @Column(name = "media_expires_at")
    private LocalDateTime mediaExpiresAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    public boolean isTerminal() {
        return STATUS_COMPLETED.equals(status)
                || STATUS_FAILED.equals(status)
                || STATUS_CANCELED.equals(status);
    }
}
