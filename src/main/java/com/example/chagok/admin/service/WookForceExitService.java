package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.HexFormat;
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
import com.example.chagok.admin.model.entity.WookParkingAuditEntity;
import com.example.chagok.admin.model.entity.WookParkingIdempotencyEntity;
import com.example.chagok.admin.repository.WookParkingAuditRepository;
import com.example.chagok.admin.repository.WookParkingIdempotencyRepository;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookForceExitService {

    private static final String SCOPE_FORCE_EXIT = "FORCE_EXIT";
    private static final int MAX_REASON_LENGTH = 200;

    private final AccessChecker accessChecker;
    private final SeatRepository seatRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final WookParkingManagementRepository managementRepository;
    private final WookParkingAuditRepository auditRepository;
    private final WookParkingIdempotencyRepository idempotencyRepository;
    private final PaymentService paymentService;
    private final NotificationService notificationService;
    private final JsonMapper jsonMapper;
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
        String requestId = parseUuid(request.requestId());
        if (request.recordId() == null) {
            throw WookAdminApiException.badRequest("INVALID_RECORD_ID", "recordId가 필요합니다.");
        }
        String reason = validateReason(request.reason());

        Long adminBranchId = admin.getBranch().getBranchId();
        String requestHash = sha256(adminBranchId + "|" + seatId + "|" + request.recordId() + "|" + reason);

        // 1) requestId 멱등성 우선 검사 (같은 키·같은 요청은 기존 결과 반환, 다른 요청은 409)
        WookParkingIdempotencyEntity existingIdem = idempotencyRepository
                .findByAdminIdAndScopeAndRequestId(admin.getAdminId(), SCOPE_FORCE_EXIT, requestId)
                .orElse(null);
        if (existingIdem != null) {
            if (!existingIdem.getRequestHash().equals(requestHash)) {
                throw WookAdminApiException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 강제 출차 요청을 보낼 수 없습니다.");
            }
            return readJson(existingIdem.getResponseJson(), ForceExitResponse.class);
        }

        // 2) 기존 주차 저장과 동일한 잠금 순서(차량 → 주차면)를 맞추기 위해 대상 기록의 vehicle을 먼저 확인·잠금
        ParkingRecordEntity requestedRecord = parkingRecordRepository.findById(request.recordId()).orElse(null);
        if (requestedRecord != null && !requestedRecord.getBranch().getBranchId().equals(adminBranchId)) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "담당 지점의 주차 기록만 처리할 수 있습니다.");
        }
        if (requestedRecord != null) {
            managementRepository.findVehicleByIdForUpdate(requestedRecord.getVehicle().getVehicleId());
        }

        // 3) 대상 주차면 비관적 잠금 및 담당 지점 권한 확인
        SeatEntity seat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> WookAdminApiException.notFound("SEAT_NOT_FOUND", "주차면을 찾을 수 없습니다."));
        Long seatBranchId = seat.getZone().getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, seatBranchId);

        // 4) 주차면에 연결된 현재 미출차 기록 재검증 (정합성·최신성·동시 새 주차 보호)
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
                throw WookAdminApiException.conflict(
                        "RECORD_ALREADY_EXITED", "이미 출차 완료된 주차 기록입니다.");
            }
            throw WookAdminApiException.conflict(
                    "NO_OPEN_RECORD", "해당 주차면에 현재 미출차 기록이 없습니다.");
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

        // 5) 단일 Clock 기준 시각을 한 번만 확정해 exitTime·정산·감사·응답에 동일 적용
        ZonedDateTime nowZoned = ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL);
        LocalDateTime nowLocal = nowZoned.toLocalDateTime();
        OffsetDateTime nowOffset = nowZoned.toOffsetDateTime();

        VehicleEntity vehicle = currentOpen.getVehicle();
        Long vehicleId = vehicle.getVehicleId();
        String plateNumber = vehicle.getPlateNumber();
        String beforeRecordStatus = currentOpen.getStatus().name();
        String beforeSeatOccupancy = seat.getOccupancyStatus().name();

        String branchName = seat.getZone().getFloor().getBranch().getName();
        Long floorId = seat.getZone().getFloor().getFloorId();
        String floorName = seat.getZone().getFloor().getFloorName();
        Long zoneId = seat.getZone().getZoneId();
        String zoneName = seat.getZone().getZoneName();
        String seatNo = seat.getSeatNo();

        // 6) 기존 ParkingRecordEntity 종료 (recordId, vehicleId, entryTime, 역사적 seat_id 보존 + 기존 정산 정책 적용)
        paymentService.settleOnExit(currentOpen, nowLocal);
        currentOpen.setExitTime(nowLocal);
        currentOpen.setStatus(RecordStatus.EXITED);
        parkingRecordRepository.saveAndFlush(currentOpen);

        // 7) 주차면 점유 EMPTY 반영 (카메라 검출 시각 lastDetectedAt과 수동 active 상태는 보존)
        seat.updateOccupancy(OccupancyStatus.EMPTY, seat.getLastDetectedAt());
        seatRepository.saveAndFlush(seat);

        // 8) 차량의 현재 seat_id가 대상 면을 가리킬 때만 해제
        managementRepository.clearVehicleSeatIfMatching(vehicleId, seatId, nowLocal);

        // 9) ADMIN_FORCE_EXIT 감사 로그 저장 (실패 시 전체 롤백)
        WookParkingAuditEntity savedAudit = auditRepository.saveAndFlush(WookParkingAuditEntity.builder()
                .eventType(WookParkingAuditEntity.EVENT_ADMIN_FORCE_EXIT)
                .requestId(requestId)
                .recordId(currentOpen.getRecordId())
                .vehicleId(vehicleId)
                .plateNumber(plateNumber)
                .branchId(adminBranchId)
                .branchName(branchName)
                .floorId(floorId)
                .floorName(floorName)
                .zoneId(zoneId)
                .zoneName(zoneName)
                .seatId(seatId)
                .seatNo(seatNo)
                .adminId(admin.getAdminId())
                .adminName(admin.getName())
                .reason(reason)
                .beforeRecordStatus(beforeRecordStatus)
                .afterRecordStatus(RecordStatus.EXITED.name())
                .beforeSeatOccupancy(beforeSeatOccupancy)
                .afterSeatOccupancy(OccupancyStatus.EMPTY.name())
                .processedAt(nowLocal)
                .build());

        ForceExitResponse response = new ForceExitResponse(
                savedAudit.getAuditId(),
                currentOpen.getRecordId(),
                vehicleId,
                seatId,
                RecordStatus.EXITED.name(),
                nowOffset,
                OccupancyStatus.EMPTY.name());

        idempotencyRepository.saveAndFlush(WookParkingIdempotencyEntity.builder()
                .adminId(admin.getAdminId())
                .scope(SCOPE_FORCE_EXIT)
                .requestId(requestId)
                .requestHash(requestHash)
                .responseJson(writeJson(response))
                .createdAt(nowLocal)
                .build());

        notificationService.signalBranchAdmins(adminBranchId, NotificationService.PARKING_CHANGED);
        return response;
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

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private <T> T readJson(String json, Class<T> type) {
        try {
            return jsonMapper.readValue(json, type);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 역직렬화에 실패했습니다.", e);
        }
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
