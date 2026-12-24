package com.example.chagok.admin.model.entity;

import java.time.LocalDateTime;
import java.time.ZoneId;

import com.example.chagok.BaseTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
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
        name = "wook_analysis_result_v2",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_wook_analysis_v2_session_vehicle",
                columnNames = { "session_id", "analysis_vehicle_id" }),
        indexes = {
                @Index(name = "idx_wook_analysis_v2_session", columnList = "session_id, entry_order"),
                @Index(name = "idx_wook_analysis_v2_record", columnList = "record_id")
        })
public class WookAnalysisResultV2Entity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE)
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "analysis_record_id")
    private Long analysisRecordId;

    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Column(name = "admin_id")
    private Long adminId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "zone_id", nullable = false)
    private Long zoneId;

    @Column(name = "analysis_vehicle_id", nullable = false, length = 64)
    private String analysisVehicleId;

    @Column(name = "entry_order", nullable = false)
    private Integer entryOrder;

    @Column(name = "initial_track_id", length = 64)
    private String initialTrackId;

    @Column(name = "plate_number", length = 20)
    private String plateNumber;

    @Column(name = "ocr_status", length = 20)
    private String ocrStatus;

    @Column(name = "match_status", nullable = false, length = 20)
    private String matchStatus;

    @Column(name = "parking_status", length = 20)
    private String parkingStatus;

    @Column(name = "seat_ids_json", columnDefinition = "TEXT")
    private String seatIdsJson;

    @Column(name = "seat_nos_json", columnDefinition = "TEXT")
    private String seatNosJson;

    @Column(name = "record_id")
    private Long recordId;

    @Column(name = "latest_version", nullable = false)
    @Builder.Default
    private Integer latestVersion = 0;

    @Column(name = "save_status", nullable = false, length = 20)
    private String saveStatus;

    @Column(name = "save_reason", length = 255)
    private String saveReason;

    @Column(name = "save_error", length = 500)
    private String saveError;

    @Column(name = "video_time_sec")
    private Double videoTimeSec;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    private void initializeCreatedAt() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        }
        if (latestVersion == null) {
            latestVersion = 0;
        }
    }
}
