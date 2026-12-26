package com.example.chagok.vehicle.model.entity;

import com.example.chagok.BaseTime;
import com.example.chagok.parking_seat.model.entity.SeatEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "vehicle")
public class VehicleEntity extends BaseTime {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "vehicle_id")
    private Long vehicleId;

    @Column(name = "plate_number", nullable = false, unique = true, length = 20)
    private String plateNumber;

    @Column(name = "vehicle_size", length = 50)
    private String vehicleSize;

    @Enumerated(EnumType.STRING)
    @Column(name = "vehicle_type", nullable = false, length = 20)
    private VehicleType vehicleType = VehicleType.NORMAL;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "seat_id")
    private SeatEntity seat; // 입차 전 또는 주차면 확인 전에는 NULL

    public VehicleEntity(String plateNumber, String vehicleSize, VehicleType vehicleType) {
        this.plateNumber = plateNumber;
        this.vehicleSize = vehicleSize;
        this.vehicleType = vehicleType;
    }

    public void changeDetails(String plateNumber, String vehicleSize, VehicleType vehicleType) {
        this.plateNumber = plateNumber;
        this.vehicleSize = vehicleSize;
        this.vehicleType = vehicleType;
    }

    /** Current location only; historical ParkingRecord.seat is deliberately preserved on exit. */
    public void changeParkingSeat(SeatEntity seat) {
        this.seat = seat;
    }
}
