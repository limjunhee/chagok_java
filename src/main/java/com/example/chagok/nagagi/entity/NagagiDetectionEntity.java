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
        name = "nagagi_detection",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_nagagi_detection_session_det", columnNames = {"session_id", "detection_id"}),
                @UniqueConstraint(name = "uk_nagagi_detection_session_seq", columnNames = {"session_id", "source_seq"})
        })
public class NagagiDetectionEntity {

    public static final String RECOGNITION_CONFIRMED = "CONFIRMED";
    public static final String RECOGNITION_UNREADABLE = "UNREADABLE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "detection_id", nullable = false, length = 80)
    private String detectionId;

    @Column(name = "source_seq", nullable = false)
    private long sourceSeq;

    @Column(name = "plate_number", length = 32)
    private String plateNumber;

    @Column(name = "recognition_status", nullable = false, length = 20)
    private String recognitionStatus;

    @Column(name = "video_time_ms")
    private Long videoTimeMs;

    @Column(name = "confidence")
    private Double confidence;

    @Column(name = "recognized_at", nullable = false)
    private LocalDateTime recognizedAt;

    @Column(name = "vehicle_id")
    private Long vehicleId;

    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "record_id")
    private Long recordId;

    @Column(name = "snapshot_id")
    private Long snapshotId;

    @Column(name = "match_error_reason", length = 300)
    private String matchErrorReason;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
