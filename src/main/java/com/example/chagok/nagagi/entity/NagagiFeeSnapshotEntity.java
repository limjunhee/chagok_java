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
        name = "nagagi_fee_snapshot",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_nagagi_fee_snapshot_record",
                columnNames = {"record_id"}))
public class NagagiFeeSnapshotEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "snapshot_id")
    private Long snapshotId;

    @Column(name = "record_id", nullable = false)
    private Long recordId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "vehicle_id", nullable = false)
    private Long vehicleId;

    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "plate_number", nullable = false, length = 32)
    private String plateNumber;

    @Column(name = "recognized_at", nullable = false)
    private LocalDateTime recognizedAt;

    @Column(name = "entry_time", nullable = false)
    private LocalDateTime entryTime;

    @Column(name = "calculated_at", nullable = false)
    private LocalDateTime calculatedAt;

    @Column(name = "parked_minutes", nullable = false)
    private long parkedMinutes;

    @Column(name = "free_minutes", nullable = false)
    private long freeMinutes;

    @Column(name = "charged_minutes", nullable = false)
    private long chargedMinutes;

    @Column(name = "total_fee", nullable = false)
    private int totalFee;

    @Column(name = "initial_paid_amount", nullable = false)
    private int initialPaidAmount;

    @Column(name = "initial_amount_due", nullable = false)
    private int initialAmountDue;

    @Column(name = "first_session_id", nullable = false, length = 36)
    private String firstSessionId;

    @Column(name = "first_detection_id", nullable = false, length = 80)
    private String firstDetectionId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
