package com.example.chagok.Parking_record.service;

import java.time.LocalDateTime;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

/** Use inside the caller's transaction, after ownership/availability checks and row locks. */
public final class ParkingStateTransitions {
    private ParkingStateTransitions() {}

    public static void park(ParkingRecordEntity record, SeatEntity seat, LocalDateTime now) {
        if (record.getExitTime() != null) throw new IllegalStateException("종료된 주차 기록은 다시 주차 처리할 수 없습니다.");
        record.setSeat(seat);
        record.setStatus(RecordStatus.PARKED);
        record.getVehicle().changeParkingSeat(seat);
        seat.updateOccupancy(OccupancyStatus.OCCUPIED, now);
    }

    public static void release(VehicleEntity vehicle, SeatEntity seat, LocalDateTime now, boolean stillInUse) {
        if (seat == null) return;
        if (vehicle.getSeat() != null && vehicle.getSeat().getSeatId().equals(seat.getSeatId())) {
            vehicle.changeParkingSeat(null);
        }
        if (!stillInUse) seat.updateOccupancy(OccupancyStatus.EMPTY, now);
    }
}
