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
@Table(name = "wook_seat_photo_analysis", uniqueConstraints = @UniqueConstraint(
        name = "uk_wook_photo_analysis_admin_req", columnNames = {"admin_id", "request_id"}))
public class WookSeatPhotoAnalysisEntity {

    @Id
    @Column(name = "analysis_id", nullable = false, length = 36)
    private String analysisId;

    @Column(name = "zone_id", nullable = false)
    private Long zoneId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "request_id", nullable = false, length = 36)
    private String requestId;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "base_revision", nullable = false)
    private long baseRevision;

    @Column(name = "is_latest", nullable = false)
    private boolean latest;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "image_width")
    private Integer imageWidth;

    @Column(name = "image_height")
    private Integer imageHeight;

    @Column(name = "result_json", columnDefinition = "TEXT")
    private String resultJson;

    @Column(name = "response_json", columnDefinition = "TEXT")
    private String responseJson;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
