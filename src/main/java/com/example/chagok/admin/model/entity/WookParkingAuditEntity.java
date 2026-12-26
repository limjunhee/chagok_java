package com.example.chagok.admin.model.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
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
@Table(name = "wook_parking_audit")
public class WookParkingAuditEntity {

    public static final String EVENT_ADMIN_FORCE_EXIT = "ADMIN_FORCE_EXIT";
    public static final String EVENT_LAYOUT_REPLACED = "LAYOUT_REPLACED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "audit_id")
    private Long auditId;

    @Column(name = "event_type", nullable = false, length = 40)
    private String eventType;

    @Column(name = "request_id", length = 36)
    private String requestId;

    @Column(name = "record_id")
    private Long recordId;

    @Column(name = "vehicle_id")
    private Long vehicleId;

    @Column(name = "plate_number", length = 20)
    private String plateNumber;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "branch_name", nullable = false, length = 50)
    private String branchName;

    @Column(name = "floor_id")
    private Long floorId;

    @Column(name = "floor_name", length = 10)
    private String floorName;

    @Column(name = "zone_id")
    private Long zoneId;

    @Column(name = "zone_name", length = 10)
    private String zoneName;

    @Column(name = "seat_id")
    private Long seatId;

    @Column(name = "seat_no", length = 10)
    private String seatNo;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "admin_name", nullable = false, length = 50)
    private String adminName;

    @Column(name = "reason", length = 200)
    private String reason;

    @Column(name = "before_record_status", length = 20)
    private String beforeRecordStatus;

    @Column(name = "after_record_status", length = 20)
    private String afterRecordStatus;

    @Column(name = "before_seat_occupancy", length = 20)
    private String beforeSeatOccupancy;

    @Column(name = "after_seat_occupancy", length = 20)
    private String afterSeatOccupancy;

    @Column(name = "processed_at", nullable = false)
    private LocalDateTime processedAt;
}
