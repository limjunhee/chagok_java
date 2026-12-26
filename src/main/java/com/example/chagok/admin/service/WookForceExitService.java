package com.example.chagok.admin.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ForceExitRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ForceExitResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.WookParkingManagementRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.payment.service.PaymentService;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WookForceExitService {

    private static final int MAX_REASON_LENGTH = 200;

    private final AccessChecker accessChecker;
    private final SeatRepository seatRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final WookParkingManagementRepository managementRepository;
    private final PaymentService paymentService;
    private final NotificationService notificationService;
    private final Clock clock;

    @Transactional
    public ForceExitResponse forceExit(LoginUser loginUser, Long seatId, ForceExitRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (seatId == null) {
            throw WookAdminApiException.badRequest("INVALID_SEAT_ID", "seatId가 필요합니다.");
        }
        if (request == null) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST", "강제 출차 요청 본문이 필요합니다.");
        }
        parseUuid(request.requestId());
        if (request.recordId() == null) {
            throw WookAdminApiException.badRequest("INVALID_RECORD_ID", "recordId가 필요합니다.");
        }
        validateReason(request.reason());

        Long adminBranchId = admin.getBranch().getBranchId();

        ParkingRecordEntity requestedRecord = parkingRecordRepository.findById(request.recordId()).orElse(null);
        if (requestedRecord != null && !requestedRecord.getBranch().getBranchId().equals(adminBranchId)) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "담당 지점의 주차 기록만 처리할 수 있습니다.");
        }
        if (requestedRecord != null) {
            managementRepository.findVehicleByIdForUpdate(requestedRecord.getVehicle().getVehicleId());
        }

        SeatEntity seat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> WookAdminApiException.notFound("SEAT_NOT_FOUND", "주차면을 찾을 수 없습니다."));
        Long seatBranchId = seat.getZone().getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, seatBranchId);

        List<ParkingRecordEntity> openRecords = parkingRecordRepository.findOpenRecordsBySeat(seatId);
        if (openRecords.size() > 1) {
            throw WookAdminApiException.conflict(
                    "DATA_INCONSISTENT",
                    "해당 주차면에 복수의 미출차 기록이 존재하여 강제 출차할 수 없습니다.",
                    Map.of("seatId", seatId, "openRecordCount", openRecords.size()));
        }
        if (openRecords.isEmpty()) {
            if (seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                throw WookAdminApiException.conflict(
                        "DATA_INCONSISTENT",
                        "주차면이 점유 상태이지만 연결된 미출차 기록이 없습니다.",
                        Map.of("seatId", seatId));
            }
            if (requestedRecord != null
                    && (requestedRecord.getExitTime() != null
                            || requestedRecord.getStatus() == RecordStatus.EXITED)) {
                throw WookAdminApiException.conflict("RECORD_ALREADY_EXITED", "이미 출차 완료된 주차 기록입니다.");
            }
            throw WookAdminApiException.conflict("NO_OPEN_RECORD", "해당 주차면에 현재 미출차 기록이 없습니다.");
        }

        ParkingRecordEntity currentOpen = openRecords.get(0);
        if (!currentOpen.getRecordId().equals(request.recordId())) {
            throw WookAdminApiException.conflict(
                    "RECORD_MISMATCH",
                    "확인한 주차 기록과 현재 점유 중인 기록이 다릅니다. 최신 상태를 다시 확인해 주세요.",
                    Map.of("expectedRecordId", request.recordId(), "currentRecordId", currentOpen.getRecordId()));
        }
        if (!currentOpen.getBranch().getBranchId().equals(adminBranchId)) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "담당 지점의 주차 기록만 처리할 수 있습니다.");
        }

        ZonedDateTime nowZoned = ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL);
        LocalDateTime nowLocal = nowZoned.toLocalDateTime();
        OffsetDateTime nowOffset = nowZoned.toOffsetDateTime();

        VehicleEntity vehicle = currentOpen.getVehicle();
        Long vehicleId = vehicle.getVehicleId();

        paymentService.settleOnExit(currentOpen, nowLocal);
        currentOpen.setExitTime(nowLocal);
        currentOpen.setStatus(RecordStatus.EXITED);
        parkingRecordRepository.saveAndFlush(currentOpen);

        seat.updateOccupancy(OccupancyStatus.EMPTY, seat.getLastDetectedAt());
        seatRepository.saveAndFlush(seat);

        managementRepository.clearVehicleSeatIfMatching(vehicleId, seatId, nowLocal);

        notificationService.signalBranchAdmins(adminBranchId, NotificationService.PARKING_CHANGED);
        return new ForceExitResponse(
                null,
                currentOpen.getRecordId(),
                vehicleId,
                seatId,
                RecordStatus.EXITED.name(),
                nowOffset,
                OccupancyStatus.EMPTY.name());
    }

    private static String parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST_ID", "requestId가 필요합니다.");
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST_ID", "requestId는 UUID 형식이어야 합니다.");
        }
    }

    private static String validateReason(String raw) {
        if (raw == null || raw.isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_REASON", "강제 출차 사유(reason)를 입력해 주세요.");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_REASON_LENGTH) {
            throw WookAdminApiException.badRequest(
                    "INVALID_REASON", "강제 출차 사유는 " + MAX_REASON_LENGTH + "자 이하여야 합니다.");
        }
        return trimmed;
    }
}
