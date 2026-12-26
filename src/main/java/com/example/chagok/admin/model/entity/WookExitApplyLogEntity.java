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
@Table(name = "wook_exit_apply_log")
public class WookExitApplyLogEntity {

    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_UNDONE = "UNDONE";
    public static final String STATUS_FAILED = "FAILED";

    @Id
    @Column(name = "event_id", length = 36)
    private String eventId;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "floor_id", nullable = false)
    private Long floorId;

    @Column(name = "zone_id", nullable = false)
    private Long zoneId;

    @Column(name = "analysis_vehicle_id", length = 64)
    private String analysisVehicleId;

    @Column(name = "track_id", length = 64)
    private String trackId;

    @Column(name = "source_seq", nullable = false)
    private long sourceSeq;

    @Column(name = "source_event_key", nullable = false, length = 160)
    private String sourceEventKey;

    @Column(name = "parking_record_id")
    private Long parkingRecordId;

    @Column(name = "vehicle_id")
    private Long vehicleId;

    @Column(name = "plate_number", length = 20)
    private String plateNumber;

    @Column(name = "seat_id")
    private Long seatId;

    @Column(name = "seat_no", length = 10)
    private String seatNo;

    @Column(name = "detected_video_time_ms")
    private Long detectedVideoTimeMs;

    @Column(name = "confidence_json", columnDefinition = "TEXT")
    private String confidenceJson;

    @Builder.Default
    @Column(name = "version", nullable = false)
    private int version = 1;

    @Column(name = "apply_status", nullable = false, length = 20)
    private String applyStatus;

    @Column(name = "before_record_status", length = 20)
    private String beforeRecordStatus;

    @Column(name = "after_record_status", length = 20)
    private String afterRecordStatus;

    @Column(name = "before_seat_occupancy", length = 20)
    private String beforeSeatOccupancy;

    @Column(name = "after_seat_occupancy", length = 20)
    private String afterSeatOccupancy;

    @Column(name = "before_vehicle_seat_id")
    private Long beforeVehicleSeatId;

    @Column(name = "after_vehicle_seat_id")
    private Long afterVehicleSeatId;

    @Column(name = "failure_code", length = 80)
    private String failureCode;

    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Column(name = "undo_request_id", length = 36)
    private String undoRequestId;

    @Column(name = "undo_expected_version")
    private Integer undoExpectedVersion;

    @Column(name = "applied_at", nullable = false)
    private LocalDateTime appliedAt;

    @Column(name = "undone_at")
    private LocalDateTime undoneAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
