package com.example.chagok.parking_seat.model.entity;

import com.example.chagok.BaseTime;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "parking_seat")
public class SeatEntity extends BaseTime {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "seat_id")
    private Long seatId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "zone_id", nullable = false)
    private ZoneEntity zone;

    @Column(name = "seat_no", nullable = false, length = 10)
    private String seatNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "seat_type", nullable = false, length = 20)
    private SeatType seatType = SeatType.NORMAL;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Enumerated(EnumType.STRING)
    @Column(name = "occupancy_status", nullable = false, length = 20)
    private OccupancyStatus occupancyStatus = OccupancyStatus.EMPTY;

    @Column(name = "last_detected_at")
    private LocalDateTime lastDetectedAt;

    @Column(name = "retired_at")
    private LocalDateTime retiredAt;

    public SeatEntity(ZoneEntity zone, String seatNo, SeatType seatType) {
        this.zone = zone;
        this.seatNo = seatNo;
        this.seatType = seatType;
    }

    public void changeDetails(String seatNo, SeatType seatType) {
        this.seatNo = seatNo;
        this.seatType = seatType;
    }

    public void changeActive(boolean active) {
        this.active = active;
    }

    public void updateOccupancy(OccupancyStatus occupancyStatus, LocalDateTime detectedAt) {
        this.occupancyStatus = occupancyStatus;
        this.lastDetectedAt = detectedAt;
    }

    public boolean isRetired() {
        return retiredAt != null;
    }

    public void retire(LocalDateTime retiredAt) {
        this.retiredAt = retiredAt;
    }
}
