package com.example.chagok.admin.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

import lombok.RequiredArgsConstructor;

/**
 * 실시간 분석(WookLiveAnalysis) 전용 직접 저장 서비스.
 * WookParkingOnlyPersistenceService는 지점(1,2,3) 제한과 알림 미발행 제약이 있어
 * 기존 구현을 변경하지 않고 기존 엔티티·리포지토리·NotificationService를 직접 조합해 트랜잭션 저장한다.
 */
@Service
@RequiredArgsConstructor
public class WookLiveAnalysisSaveService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final BranchRepository branchRepository;
    private final SeatRepository seatRepository;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final WookParkingOnlyRepository wookParkingOnlyRepository;
    private final ObjectProvider<NotificationService> notificationServiceProvider;

    @Transactional(readOnly = true)
    public Set<Long> findOccupiedSeatIds(Long zoneId) {
        List<SeatEntity> zoneSeats = seatRepository.findAllByZone_ZoneId(zoneId);
        Set<Long> validZoneSeatIds = new HashSet<>(zoneSeats.size());
        Set<Long> occupied = new LinkedHashSet<>();
        for (SeatEntity seat : zoneSeats) {
            validZoneSeatIds.add(seat.getSeatId());
            if (seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                occupied.add(seat.getSeatId());
            }
        }
        List<Long> openRecordSeatIds = wookParkingOnlyRepository.findOpenRecordSeatIdsByZoneId(zoneId);
        if (openRecordSeatIds != null) {
            for (Long openSeatId : openRecordSeatIds) {
                if (openSeatId != null && validZoneSeatIds.contains(openSeatId)) {
                    occupied.add(openSeatId);
                }
            }
        }
        return occupied;
    }

    @Transactional
    public ParkingRecordDto saveDirectParking(DirectSaveCommand cmd) {
        // 1) 기존 차량 행 잠금 후 현재 주차면 연결 여부 및 모든 지점의 미출차 기록 존재 여부를 다시 검사한다.
        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpaceForUpdate(cmd.normalizedPlate()).orElse(null);
        if (vehicle != null && (vehicle.getSeat() != null
                || wookParkingOnlyRepository.existsOpenRecordByVehicleId(vehicle.getVehicleId()))) {
            throw WookLiveAnalysisException.conflict(
                    "VEHICLE_ALREADY_PARKED",
                    "이미 주차 중이거나 미출차 주차 기록이 존재하는 차량입니다: " + vehicle.getPlateNumber());
        }

        // 2) 대상 주차면을 비관적 잠금으로 조회해 세션 구역·층·지점 소속, 활성 상태, 점유/미출차 여부를 재검사한다.
        SeatEntity targetSeat = seatRepository.findByIdForUpdate(cmd.seatId())
                .orElseThrow(() -> WookLiveAnalysisException.unprocessable(
                        "INVALID_SEAT", "DB에서 주차면을 찾을 수 없습니다."));
        if (targetSeat.isRetired()
                || !targetSeat.getZone().getZoneId().equals(cmd.zoneId())
                || !targetSeat.getZone().getFloor().getFloorId().equals(cmd.floorId())
                || !targetSeat.getZone().getFloor().getBranch().getBranchId().equals(cmd.branchId())) {
            throw WookLiveAnalysisException.unprocessable(
                    "INVALID_SEAT", "선택한 주차면이 세션의 실제 지점·층·구역에 속하지 않습니다.");
        }
        if (!targetSeat.isActive()
                || !targetSeat.getZone().isActive()
                || !targetSeat.getZone().getFloor().isActive()) {
            throw WookLiveAnalysisException.unprocessable(
                    "INACTIVE_SEAT", "비활성화된 주차면·구역·층에는 저장할 수 없습니다.");
        }
        Long existingVehicleId = vehicle == null ? -1L : vehicle.getVehicleId();
        if (targetSeat.getOccupancyStatus() == OccupancyStatus.OCCUPIED
                || wookParkingOnlyRepository.existsOpenRecordBySeatId(cmd.seatId())
                || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(cmd.seatId(), existingVehicleId)) {
            throw WookLiveAnalysisException.conflict(
                    "SEAT_OCCUPIED", "이미 점유 중이거나 미출차 기록이 있는 주차면입니다: " + targetSeat.getSeatNo());
        }

        // 3) 신규 번호판이면 NORMAL 차량 엔티티를 생성한다.
        if (vehicle == null) {
            vehicle = vehicleRepository.saveAndFlush(
                    new VehicleEntity(cmd.normalizedPlate(), null, VehicleType.NORMAL));
        }
        Long vehicleId = vehicle.getVehicleId();

        // 4) 차량의 현재 주차면을 연결한다.
        LocalDateTime now = LocalDateTime.now(SEOUL);
        int updated = wookParkingOnlyRepository.updateVehicleSeat(vehicleId, targetSeat, now);
        if (updated != 1) {
            throw new IllegalStateException("차량의 현재 주차면 연결 갱신에 실패했습니다.");
        }

        // clearAutomatically=true 이후 관리 엔티티를 다시 조회한다(트랜잭션 행 잠금 유지).
        BranchEntity managedBranch = branchRepository.findById(cmd.branchId())
                .orElseThrow(() -> WookLiveAnalysisException.unprocessable("INVALID_BRANCH", "지점을 찾을 수 없습니다."));
        SeatEntity managedSeat = seatRepository.findById(cmd.seatId())
                .orElseThrow(() -> WookLiveAnalysisException.unprocessable("INVALID_SEAT", "주차면을 찾을 수 없습니다."));
        VehicleEntity managedVehicle = vehicleRepository.findById(vehicleId)
                .orElseThrow(() -> new IllegalStateException("저장된 차량 정보를 다시 조회하지 못했습니다."));

        // 5) ParkingRecord(PARKED) 생성 — entryTime은 영상 PTS가 아니라 요청의 실제 일시를 사용한다.
        ParkingRecordEntity newRecord = ParkingRecordEntity.builder()
                .branch(managedBranch)
                .seat(managedSeat)
                .vehicle(managedVehicle)
                .entryTime(cmd.entryTime())
                .exitTime(null)
                .status(RecordStatus.PARKED)
                .build();
        ParkingRecordEntity savedRecord = parkingRecordRepository.saveAndFlush(newRecord);

        // 6) 주차면 점유 상태를 OCCUPIED로 갱신한다.
        managedSeat.updateOccupancy(OccupancyStatus.OCCUPIED, now);
        seatRepository.saveAndFlush(managedSeat);

        // 7) 기존 지점 화면 갱신 알림 발행 방식을 재사용한다(afterCommit 시점에 전송).
        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(cmd.branchId(), NotificationService.PARKING_CHANGED);
        }

        return ParkingRecordDto.entityToDto(savedRecord);
    }

    @Transactional(readOnly = true)
    public WookLiveAnalysisException classifySaveConflict(Long seatId, String normalizedPlate) {
        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpace(normalizedPlate).orElse(null);
        if (vehicle != null && (vehicle.getSeat() != null
                || wookParkingOnlyRepository.existsOpenRecordByVehicleId(vehicle.getVehicleId()))) {
            return WookLiveAnalysisException.conflict(
                    "VEHICLE_ALREADY_PARKED",
                    "이미 주차 중이거나 미출차 주차 기록이 존재하는 차량입니다: " + vehicle.getPlateNumber());
        }
        SeatEntity seat = seatRepository.findById(seatId).orElse(null);
        if (seat != null && (seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED
                || wookParkingOnlyRepository.existsOpenRecordBySeatId(seatId))) {
            return WookLiveAnalysisException.conflict(
                    "SEAT_OCCUPIED", "이미 점유 중이거나 미출차 기록이 있는 주차면입니다: " + seat.getSeatNo());
        }
        return WookLiveAnalysisException.conflict(
                "SAVE_CONFLICT", "동시 저장 충돌이 발생했습니다. 상태를 확인한 뒤 다시 시도해 주세요.");
    }

    public record DirectSaveCommand(
            Long branchId,
            Long floorId,
            Long zoneId,
            Long seatId,
            String normalizedPlate,
            LocalDateTime entryTime) {
    }
}
