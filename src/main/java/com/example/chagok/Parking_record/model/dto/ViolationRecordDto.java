package com.example.chagok.Parking_record.model.dto;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;

// 위반 주차 화면에서 사용하는 확인 필요 기록입니다. 위치가 불명확하면 NULL을 유지합니다.
public record ViolationRecordDto(
        Long recordId, Long branchId, String branchName,
        String floorName, String zoneName, String seatNo,
        String plateNumber, RecordStatus status,
        OffsetDateTime detectedAt, boolean detectedAtEstimated) {

    public static ViolationRecordDto from(ParkingRecordEntity record) {
        var seat = record.getSeat();
        var zone = seat == null ? null : seat.getZone();
        var floor = zone == null ? null : zone.getFloor();
        LocalDateTime detectedAt = record.getStatusChangedAt();
        boolean estimated = detectedAt == null;
        if (detectedAt == null) detectedAt = record.getUpdatedAt();
        if (detectedAt == null) detectedAt = record.getEntryTime();

        return new ViolationRecordDto(
                record.getRecordId(), record.getBranch().getBranchId(), record.getBranch().getName(),
                floor == null ? null : floor.getFloorName(),
                zone == null ? null : zone.getZoneName(),
                seat == null ? null : seat.getSeatNo(),
                record.getVehicle().getPlateNumber(), record.getStatus(),
                detectedAt == null ? null : detectedAt.atZone(ZoneId.of("Asia/Seoul")).toOffsetDateTime(),
                estimated);
    }
}
