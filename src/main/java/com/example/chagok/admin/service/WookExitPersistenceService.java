package com.example.chagok.admin.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookExitDtos.ApplyLogItem;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContext;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContextSeat;
import com.example.chagok.admin.model.dto.WookExitDtos.RestoredDbState;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoRequest;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookExitApplyLogEntity;
import com.example.chagok.admin.model.entity.WookExitSessionEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookExitApplyLogRepository;
import com.example.chagok.admin.repository.WookExitSessionRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.repository.VehicleRepository;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookExitPersistenceService {

    private static final Pattern DIGITS_ONLY = Pattern.compile("[0-9]+");

    private final AccessChecker accessChecker;
    private final ZoneRepository zoneRepository;
    private final SeatRepository seatRepository;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final WookZoneLayoutV2Repository zoneLayoutRepository;
    private final WookExitSessionRepository sessionRepository;
    private final WookExitApplyLogRepository applyLogRepository;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final ApplicationEventPublisher eventPublisher;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public void verifyAdmin(LoginUser loginUser) {
        accessChecker.findAdmin(loginUser);
    }

    @Transactional(readOnly = true)
    public AuthorizedAdminBranch resolveAuthorizedAdmin(LoginUser loginUser, Long requestedBranchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long adminBranchId = admin.getBranch().getBranchId();
        if (requestedBranchId != null) {
            accessChecker.checkAdminBranch(loginUser, requestedBranchId);
            return new AuthorizedAdminBranch(admin.getAdminId(), requestedBranchId);
        }
        return new AuthorizedAdminBranch(admin.getAdminId(), adminBranchId);
    }

    @Transactional(readOnly = true)
    public void verifyAdminSessionOwnership(LoginUser loginUser, Long ownerAdminId, Long branchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        accessChecker.checkAdminBranch(loginUser, branchId);
        if (!admin.getAdminId().equals(ownerAdminId)) {
            throw WookExitException.forbidden(
                    "EXIT_SESSION_FORBIDDEN", "본인이 시작한 출차 분석 세션만 접근할 수 있습니다.");
        }
    }

    /**
     * 초기 조회:
     * 1. 로그인 관리자 담당 지점 확인
     * 2. 선택 zoneId의 층·지점 확인
     * 3. 해당 구역의 실제 주차면 전체 조회 (retired 제외)
     * 4. 면별 status=PARKED AND exit_time IS NULL 기록 조회 (EXITING 제외)
     * 5. vehicle_id로 실제 번호판 조회 및 차량 연결 충돌 검증
     * 6. 실제 정규화 polygon과 함께 초기 스냅샷 확정
     */
    @Transactional(readOnly = true)
    public AuthorizedExitZoneSnapshot loadInitialZoneSnapshot(LoginUser loginUser, Long zoneId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (zoneId == null) {
            throw WookExitException.badRequest("INVALID_ZONE_ID", "zoneId가 필요합니다.");
        }

        ZoneEntity zone = zoneRepository.findById(zoneId)
                .orElseThrow(() -> WookExitException.notFound("ZONE_NOT_FOUND", "구역을 찾을 수 없습니다."));
        Long floorId = zone.getFloor().getFloorId();
        Long branchId = zone.getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);

        List<SeatEntity> seatEntities = seatRepository.findAllByZone_ZoneId(zoneId);
        if (seatEntities.isEmpty()) {
            throw WookExitException.unprocessable("ZONE_SEATS_EMPTY", "해당 구역에 등록된 주차면이 없습니다.");
        }

        Map<Long, SeatEntity> seatsById = new LinkedHashMap<>(seatEntities.size());
        Map<Long, String> canonicalById = new HashMap<>(seatEntities.size());
        Set<String> seenCanonical = new HashSet<>(seatEntities.size());
        List<Long> seatIds = new ArrayList<>(seatEntities.size());

        for (SeatEntity seat : seatEntities) {
            String seatNo = seat.getSeatNo();
            if (seatNo == null || seatNo.isBlank()) {
                throw WookExitException.unprocessable(
                        "INVALID_ZONE_SEAT", "구역에 번호가 비어 있는 주차면이 포함되어 있습니다.");
            }
            String canonical = WookPersistenceV2Service.canonicalSeatNo(seatNo, zone.getZoneName());
            if (!seenCanonical.add(canonical)) {
                throw WookExitException.conflict(
                        "DUPLICATE_CANONICAL_SEAT_NO",
                        "구역 내 정규화 주차면 번호(" + canonical + ")가 중복되어 출차 분석을 시작할 수 없습니다.");
            }
            seatsById.put(seat.getSeatId(), seat);
            canonicalById.put(seat.getSeatId(), canonical);
            seatIds.add(seat.getSeatId());
        }

        WookZoneLayoutV2Entity layoutEntity = zoneLayoutRepository.findById(zoneId)
                .orElseThrow(() -> WookExitException.unprocessable(
                        "LAYOUT_NOT_REGISTERED",
                        "해당 구역에 등록된 주차면 배치가 없습니다. 먼저 주차면 배치를 등록해 주세요."));

        ValidatedLayout validatedLayout = validateLayout(zoneId, layoutEntity, seatsById, canonicalById);

        // 면별 물리적 점유 미출차 기록(exit_time IS NULL AND status <> EXITING) 전체 조회
        // - 종료된 과거 기록(exit_time IS NOT NULL)과 EXITING의 과거 주차 위치는 현재 점유에서 제외
        // - PARKED 외 불명확 상태(ENTERED/NEEDS_CHECK)가 면에 연결돼 있으면 구체적 충돌 사유로 거부
        List<ParkingRecordEntity> activeOpenRecords = applyLogRepository.findPhysicallyOccupyingOpenRecordsBySeatIds(seatIds);
        Map<Long, List<ParkingRecordEntity>> activeOpenBySeatId = new HashMap<>();
        Map<Long, Long> seatIdByVehicleId = new HashMap<>();

        if (activeOpenRecords != null) {
            for (ParkingRecordEntity record : activeOpenRecords) {
                if (record.getSeat() == null || record.getVehicle() == null) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT", "주차 기록의 주차면 또는 차량 연결 정보가 올바르지 않습니다.");
                }
                Long seatId = record.getSeat().getSeatId();
                Long vehicleId = record.getVehicle().getVehicleId();
                if (!record.getBranch().getBranchId().equals(branchId)) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "주차 기록(record_id=" + record.getRecordId() + ")의 지점이 구역 지점과 일치하지 않습니다.");
                }
                activeOpenBySeatId.computeIfAbsent(seatId, k -> new ArrayList<>()).add(record);
                if (record.getStatus() == RecordStatus.PARKED) {
                    Long previousSeatForVehicle = seatIdByVehicleId.putIfAbsent(vehicleId, seatId);
                    if (previousSeatForVehicle != null) {
                        throw WookExitException.conflict(
                                "INITIAL_DB_CONFLICT",
                                "동일 차량(vehicle_id=" + vehicleId + ")에 복수의 PARKED 미출차 기록이 존재합니다.");
                    }
                }
            }
        }

        // 현재 구역 주차면을 가리키는 차량 연결 조회 (충돌 검증용)
        List<VehicleEntity> linkedVehicles = applyLogRepository.findVehiclesPointingToSeats(seatIds);
        Map<Long, List<VehicleEntity>> vehiclesBySeatId = new HashMap<>();
        if (linkedVehicles != null) {
            for (VehicleEntity vehicle : linkedVehicles) {
                if (vehicle.getSeat() != null) {
                    vehiclesBySeatId.computeIfAbsent(vehicle.getSeat().getSeatId(), k -> new ArrayList<>())
                            .add(vehicle);
                }
            }
        }

        List<ExitContextSeat> snapshotSeats = new ArrayList<>(seatsById.size());
        Map<Long, ExitContextSeat> parkedSnapshotsBySeatId = new LinkedHashMap<>();

        for (Long seatId : validatedLayout.sortedSeatIds()) {
            SeatEntity seat = seatsById.get(seatId);
            List<List<Double>> polygon = validatedLayout.polygonsBySeatId().get(seatId);
            List<ParkingRecordEntity> seatOpenRecords = activeOpenBySeatId.getOrDefault(seatId, List.of());
            List<VehicleEntity> seatLinkedVehicles = vehiclesBySeatId.getOrDefault(seatId, List.of());

            if (seatOpenRecords.size() > 1) {
                throw WookExitException.conflict(
                        "INITIAL_DB_CONFLICT",
                        "주차면 " + seat.getSeatNo() + "에 미출차 기록이 여러 건("
                                + seatOpenRecords.size() + "건) 존재합니다.",
                        Map.of("seat_id", seatId, "record_count", seatOpenRecords.size()));
            }

            if (seatOpenRecords.size() == 1) {
                ParkingRecordEntity record = seatOpenRecords.get(0);
                if (record.getStatus() != RecordStatus.PARKED) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "주차면 " + seat.getSeatNo() + "에 상태가 불명확한 미출차 기록(record_id="
                                    + record.getRecordId() + ", status=" + record.getStatus() + ")이 존재합니다.");
                }
                VehicleEntity vehicle = record.getVehicle();
                Long vehicleId = vehicle.getVehicleId();
                String plate = vehicle.getPlateNumber();
                if (plate == null || plate.isBlank()) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "주차면 " + seat.getSeatNo() + "에 연결된 차량(vehicle_id=" + vehicleId + ")의 번호판이 비어 있습니다.");
                }
                if (seat.getOccupancyStatus() != OccupancyStatus.OCCUPIED) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "주차면 " + seat.getSeatNo() + "에 PARKED 기록이 있지만 점유 상태가 OCCUPIED가 아닙니다("
                                    + seat.getOccupancyStatus() + ").");
                }
                if (vehicle.getSeat() == null || !vehicle.getSeat().getSeatId().equals(seatId)) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "차량(" + plate + ")의 현재 연결 주차면(seat_id="
                                    + (vehicle.getSeat() == null ? "null" : vehicle.getSeat().getSeatId())
                                    + ")이 PARKED 기록의 주차면(seat_id=" + seatId + ")과 일치하지 않습니다.");
                }
                for (VehicleEntity linked : seatLinkedVehicles) {
                    if (!linked.getVehicleId().equals(vehicleId)) {
                        throw WookExitException.conflict(
                                "INITIAL_DB_CONFLICT",
                                "주차면 " + seat.getSeatNo() + "에 다른 차량(" + linked.getPlateNumber()
                                        + ")이 연결되어 있어 충돌이 발생했습니다.");
                    }
                }

                ExitContextSeat contextSeat = new ExitContextSeat(
                        seatId,
                        seat.getSeatNo(),
                        polygon,
                        OccupancyStatus.OCCUPIED.name(),
                        record.getRecordId(),
                        vehicleId,
                        plate,
                        RecordStatus.PARKED.name());
                snapshotSeats.add(contextSeat);
                parkedSnapshotsBySeatId.put(seatId, contextSeat);
            } else {
                // 물리적 점유 미출차 기록이 없는 빈 면 (종료된 과거 기록 및 EXITING 과거 위치는 제외됨)
                if (seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "주차면 " + seat.getSeatNo() + "이 OCCUPIED 상태이지만 PARKED 미출차 기록이 없습니다.");
                }
                if (seat.getOccupancyStatus() == OccupancyStatus.UNKNOWN) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "주차면 " + seat.getSeatNo() + "의 점유 상태가 UNKNOWN입니다. 점유 상태를 정리한 뒤 다시 시도해 주세요.");
                }
                if (!seatLinkedVehicles.isEmpty()) {
                    throw WookExitException.conflict(
                            "INITIAL_DB_CONFLICT",
                            "빈 주차면 " + seat.getSeatNo() + "에 차량(" + seatLinkedVehicles.get(0).getPlateNumber()
                                    + ") 연결이 남아 있어 충돌이 발생했습니다.");
                }
                snapshotSeats.add(new ExitContextSeat(
                        seatId,
                        seat.getSeatNo(),
                        polygon,
                        OccupancyStatus.EMPTY.name(),
                        null,
                        null,
                        null,
                        null));
            }
        }

        ExitContext exitContext = new ExitContext(
                zoneId,
                validatedLayout.referenceWidth(),
                validatedLayout.referenceHeight(),
                List.copyOf(snapshotSeats));

        return new AuthorizedExitZoneSnapshot(
                admin.getAdminId(),
                branchId,
                floorId,
                zoneId,
                zone.getZoneName(),
                exitContext,
                Map.copyOf(parkedSnapshotsBySeatId));
    }

    @Transactional
    public WookExitSessionEntity createSessionRecord(
            String sessionId,
            AuthorizedExitZoneSnapshot snapshot,
            String initialSnapshotJson,
            String mediaPath,
            String mediaContentType,
            long mediaSizeBytes,
            LocalDateTime mediaExpiresAt) {
        LocalDateTime now = nowSeoul();
        WookExitSessionEntity entity = WookExitSessionEntity.builder()
                .sessionId(sessionId)
                .adminId(snapshot.adminId())
                .branchId(snapshot.branchId())
                .floorId(snapshot.floorId())
                .zoneId(snapshot.zoneId())
                .zoneName(snapshot.zoneName())
                .status(WookExitSessionEntity.STATUS_VALIDATING)
                .initialSnapshotJson(initialSnapshotJson)
                .processedFrames(0)
                .lastEventSeq(0L)
                .mediaPath(mediaPath)
                .mediaContentType(mediaContentType)
                .mediaSizeBytes(mediaSizeBytes)
                .mediaExpiresAt(mediaExpiresAt)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return sessionRepository.saveAndFlush(entity);
    }

    @Transactional
    public void updateSessionMilestone(SessionMilestoneUpdate update) {
        sessionRepository.findById(update.sessionId()).ifPresent(entity -> {
            LocalDateTime now = nowSeoul();
            if (update.status() != null) {
                entity.setStatus(update.status());
            }
            if (update.vehiclesJson() != null) {
                entity.setVehiclesJson(update.vehiclesJson());
            }
            if (update.processedFrames() != null) {
                entity.setProcessedFrames(update.processedFrames());
            }
            if (update.totalFrames() != null) {
                entity.setTotalFrames(update.totalFrames());
            }
            if (update.processedUntilMs() != null) {
                entity.setProcessedUntilMs(update.processedUntilMs());
            }
            if (update.durationMs() != null) {
                entity.setDurationMs(update.durationMs());
            }
            if (update.lastEventSeq() != null) {
                entity.setLastEventSeq(update.lastEventSeq());
            }
            if (update.updateError()) {
                entity.setErrorCode(update.errorCode());
                entity.setErrorMessage(update.errorMessage());
            }
            if (update.timelinePath() != null) {
                entity.setTimelinePath(update.timelinePath());
                entity.setTimelineSizeBytes(update.timelineSizeBytes());
            }
            if (update.mediaExpiresAt() != null) {
                entity.setMediaExpiresAt(update.mediaExpiresAt());
            }
            if (update.finished() && entity.getFinishedAt() == null) {
                entity.setFinishedAt(now);
            }
            entity.setUpdatedAt(now);
            sessionRepository.saveAndFlush(entity);
        });
    }

    @Transactional
    public void clearExpiredMediaPaths(String sessionId) {
        sessionRepository.findById(sessionId).ifPresent(entity -> {
            entity.setMediaPath(null);
            entity.setMediaSizeBytes(null);
            entity.setTimelinePath(null);
            entity.setTimelineSizeBytes(null);
            entity.setUpdatedAt(nowSeoul());
            sessionRepository.saveAndFlush(entity);
        });
    }

    @Transactional(readOnly = true)
    public Optional<WookExitSessionEntity> findSessionEntity(String sessionId) {
        return sessionRepository.findById(sessionId);
    }

    @Transactional(readOnly = true)
    public Optional<WookExitSessionEntity> findLatestSessionEntity(Long adminId, Long branchId) {
        return sessionRepository.findFirstByAdminIdAndBranchIdOrderByCreatedAtDesc(adminId, branchId);
    }

    @Transactional(readOnly = true)
    public List<WookExitSessionEntity> findSessionsWithExpiredMedia() {
        return sessionRepository.findSessionsWithExpiredMedia(nowSeoul());
    }

    @Transactional(readOnly = true)
    public List<WookExitSessionEntity> findFinishedSessionsWithMediaOldestFirst() {
        return sessionRepository.findFinishedSessionsWithMediaOldestFirst();
    }

    /**
     * 완전 이탈(seat_departed) 시 단일 트랜잭션으로 자동 DB 반영:
     * - ParkingRecord: PARKED -> EXITING (exit_time=NULL, entry_time, seat_id, fee/payment 불변)
     * - Seat: OCCUPIED -> EMPTY (active 불변)
     * - Vehicle: 현재 seat 연결 해제 (다른 차량 연결은 절대 건드리지 않음)
     * - WookExitApplyLogEntity 저장
     * - 커밋 완료 후 WookExitSeatAvailableEvent + 지점 화면 갱신 신호 발행
     */
    @Transactional
    public ApplyDepartureOutcome applySeatDeparted(ApplyDepartureCommand cmd) {
        // 1) 중복 source_seq / source_event_key / (session_id, parking_record_id) 멱등 선검사
        Optional<WookExitApplyLogEntity> existingBySeq = applyLogRepository
                .findBySessionIdAndSourceSeq(cmd.sessionId(), cmd.sourceSeq());
        if (existingBySeq.isPresent()) {
            return ApplyDepartureOutcome.duplicate(existingBySeq.get());
        }
        Optional<WookExitApplyLogEntity> existingByKey = applyLogRepository
                .findBySessionIdAndSourceEventKey(cmd.sessionId(), cmd.sourceEventKey());
        if (existingByKey.isPresent()) {
            return ApplyDepartureOutcome.duplicate(existingByKey.get());
        }
        Optional<WookExitApplyLogEntity> existingByRecord = applyLogRepository
                .findActiveOrUndoneBySessionAndRecord(cmd.sessionId(), cmd.parkingRecordId());
        if (existingByRecord.isPresent()) {
            return ApplyDepartureOutcome.duplicate(existingByRecord.get());
        }

        // 2) 교착 방지를 위해 기존 기능과 동일한 잠금 순서(Vehicle -> Seat -> ParkingRecord) 적용
        VehicleEntity vehicle = applyLogRepository.findVehicleByIdForUpdate(cmd.vehicleId())
                .orElseThrow(() -> WookExitException.conflict(
                        "VEHICLE_NOT_FOUND", "대상 차량을 DB에서 찾을 수 없습니다(vehicle_id=" + cmd.vehicleId() + ")."));
        SeatEntity seat = seatRepository.findByIdForUpdate(cmd.seatId())
                .orElseThrow(() -> WookExitException.conflict(
                        "SEAT_NOT_FOUND", "대상 주차면을 DB에서 찾을 수 없습니다(seat_id=" + cmd.seatId() + ")."));
        ParkingRecordEntity record = applyLogRepository.findParkingRecordByIdForUpdate(cmd.parkingRecordId())
                .orElseThrow(() -> WookExitException.conflict(
                        "RECORD_NOT_FOUND", "대상 주차 기록을 DB에서 찾을 수 없습니다(record_id=" + cmd.parkingRecordId() + ")."));

        // 3) 잠금 획득 후 멱등성 재검사 (동시 중복 수신/되돌림 후 재적용 완전 차단)
        Optional<WookExitApplyLogEntity> existingAfterLock = applyLogRepository
                .findActiveOrUndoneBySessionAndRecord(cmd.sessionId(), cmd.parkingRecordId());
        if (existingAfterLock.isPresent()) {
            return ApplyDepartureOutcome.duplicate(existingAfterLock.get());
        }

        // 4) 실제 DB 상태가 초기 스냅샷과 일치하는지 검증 (임의 덮어쓰기 금지)
        if (!record.getBranch().getBranchId().equals(cmd.branchId())
                || !record.getVehicle().getVehicleId().equals(cmd.vehicleId())
                || record.getSeat() == null
                || !record.getSeat().getSeatId().equals(cmd.seatId())) {
            throw WookExitException.conflict(
                    "RECORD_RELATION_MISMATCH",
                    "주차 기록의 지점·차량·주차면 관계가 초기 스냅샷과 일치하지 않습니다.");
        }
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            throw WookExitException.conflict(
                    "RECORD_ALREADY_EXITED", "해당 주차 기록은 이미 최종 출차 완료 상태입니다.");
        }
        if (record.getStatus() != RecordStatus.PARKED) {
            throw WookExitException.conflict(
                    "RECORD_NOT_PARKED",
                    "해당 주차 기록이 PARKED 상태가 아니므로 이탈 반영할 수 없습니다(현재=" + record.getStatus() + ").");
        }
        if (seat.isRetired()
                || !seat.getZone().getZoneId().equals(cmd.zoneId())
                || !seat.getZone().getFloor().getFloorId().equals(cmd.floorId())
                || !seat.getZone().getFloor().getBranch().getBranchId().equals(cmd.branchId())) {
            throw WookExitException.conflict(
                    "SEAT_SCOPE_MISMATCH", "주차면의 구역·층·지점 소속이 세션과 일치하지 않거나 제외된 주차면입니다.");
        }
        if (seat.getOccupancyStatus() != OccupancyStatus.OCCUPIED) {
            throw WookExitException.conflict(
                    "SEAT_NOT_OCCUPIED",
                    "주차면 점유 상태가 OCCUPIED가 아니므로 이탈 반영할 수 없습니다(현재=" + seat.getOccupancyStatus() + ").");
        }
        Long beforeVehicleSeatId = vehicle.getSeat() == null ? null : vehicle.getSeat().getSeatId();
        if (beforeVehicleSeatId != null && !beforeVehicleSeatId.equals(cmd.seatId())) {
            throw WookExitException.conflict(
                    "VEHICLE_LINKED_TO_OTHER_SEAT",
                    "차량이 다른 주차면(seat_id=" + beforeVehicleSeatId + ")에 연결되어 있어 변경할 수 없습니다.");
        }
        List<VehicleEntity> linkedToSeat = applyLogRepository.findVehiclesPointingToSeats(List.of(cmd.seatId()));
        for (VehicleEntity other : linkedToSeat) {
            if (!other.getVehicleId().equals(cmd.vehicleId())) {
                throw WookExitException.conflict(
                        "OTHER_VEHICLE_LINKED_TO_SEAT",
                        "다른 차량(" + other.getPlateNumber() + ")이 해당 주차면에 연결되어 있어 해제할 수 없습니다.");
            }
        }
        List<ParkingRecordEntity> activeOnSeat = parkingRecordRepository.findOpenRecordsBySeat(cmd.seatId());
        if (activeOnSeat != null) {
            for (ParkingRecordEntity otherRecord : activeOnSeat) {
                if (!otherRecord.getRecordId().equals(cmd.parkingRecordId())) {
                    throw WookExitException.conflict(
                            "OTHER_RECORD_OCCUPYING_SEAT",
                            "다른 차량의 미출차 기록(record_id=" + otherRecord.getRecordId()
                                    + ")이 해당 주차면을 점유 중이어서 비울 수 없습니다.");
                }
            }
        }

        // 5) 확정된 서버 현재 시각 한 번만 계산 (원본 영상 PTS를 DB 시각으로 사용하지 않음)
        LocalDateTime now = nowSeoul();
        String beforeRecordStatus = record.getStatus().name();
        String beforeSeatOccupancy = seat.getOccupancyStatus().name();

        // 6) 한 트랜잭션에서 ParkingRecord -> EXITING, Seat -> EMPTY, ApplyLog 저장, Vehicle seat 해제
        record.setStatus(RecordStatus.EXITING);
        // exitTime(NULL), entryTime, seat(과거 이력), feeAmount, paymentState 모두 유지
        parkingRecordRepository.saveAndFlush(record);

        seat.updateOccupancy(OccupancyStatus.EMPTY, now);
        // active(관리자 사용금지 설정) 유지
        seatRepository.saveAndFlush(seat);

        String eventId = UUID.randomUUID().toString();
        WookExitApplyLogEntity savedLog;
        try {
            savedLog = applyLogRepository.saveAndFlush(WookExitApplyLogEntity.builder()
                    .eventId(eventId)
                    .sessionId(cmd.sessionId())
                    .branchId(cmd.branchId())
                    .floorId(cmd.floorId())
                    .zoneId(cmd.zoneId())
                    .analysisVehicleId(cmd.analysisVehicleId())
                    .trackId(cmd.trackId())
                    .sourceSeq(cmd.sourceSeq())
                    .sourceEventKey(cmd.sourceEventKey())
                    .parkingRecordId(cmd.parkingRecordId())
                    .vehicleId(cmd.vehicleId())
                    .plateNumber(vehicle.getPlateNumber())
                    .seatId(cmd.seatId())
                    .seatNo(seat.getSeatNo())
                    .detectedVideoTimeMs(cmd.detectedVideoTimeMs())
                    .confidenceJson(cmd.confidenceJson())
                    .version(1)
                    .applyStatus(WookExitApplyLogEntity.STATUS_APPLIED)
                    .beforeRecordStatus(beforeRecordStatus)
                    .afterRecordStatus(RecordStatus.EXITING.name())
                    .beforeSeatOccupancy(beforeSeatOccupancy)
                    .afterSeatOccupancy(OccupancyStatus.EMPTY.name())
                    .beforeVehicleSeatId(beforeVehicleSeatId)
                    .afterVehicleSeatId(null)
                    .appliedAt(now)
                    .updatedAt(now)
                    .build());
        } catch (DataIntegrityViolationException duplicate) {
            throw WookExitException.conflict("DUPLICATE_APPLY_EVENT", "동일 이탈 이벤트가 이미 처리되었습니다.");
        }

        if (beforeVehicleSeatId != null) {
            int updated = applyLogRepository.clearVehicleSeatIfMatching(cmd.vehicleId(), cmd.seatId(), now);
            if (updated != 1) {
                throw WookExitException.conflict(
                        "VEHICLE_SEAT_UNLINK_CONFLICT", "차량의 현재 주차면 연결 상태가 변경되어 해제할 수 없습니다.");
            }
        }

        // 7) 트랜잭션 커밋 이후에만 '주차면 사용 가능' 도메인 이벤트 및 지점 화면 갱신 신호 발행
        WookExitSeatAvailableEvent availableEvent = new WookExitSeatAvailableEvent(
                cmd.seatId(),
                seat.getSeatNo(),
                cmd.branchId(),
                cmd.floorId(),
                cmd.zoneId(),
                cmd.sessionId(),
                savedLog.getEventId(),
                cmd.parkingRecordId(),
                cmd.vehicleId(),
                now);
        publishAfterCommit(availableEvent);

        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(cmd.branchId(), NotificationService.PARKING_CHANGED);
        }

        return ApplyDepartureOutcome.applied(savedLog);
    }

    @Transactional
    public WookExitApplyLogEntity recordFailedApplyLog(
            String sessionId,
            Long branchId,
            Long floorId,
            Long zoneId,
            String analysisVehicleId,
            String trackId,
            long sourceSeq,
            String sourceEventKey,
            Long parkingRecordId,
            Long vehicleId,
            String plateNumber,
            Long seatId,
            String seatNo,
            Long detectedVideoTimeMs,
            String confidenceJson,
            String failureCode,
            String failureReason) {
        Optional<WookExitApplyLogEntity> existingSeq = applyLogRepository
                .findBySessionIdAndSourceSeq(sessionId, sourceSeq);
        if (existingSeq.isPresent()) {
            return existingSeq.get();
        }
        Optional<WookExitApplyLogEntity> existingKey = applyLogRepository
                .findBySessionIdAndSourceEventKey(sessionId, sourceEventKey);
        if (existingKey.isPresent()) {
            return existingKey.get();
        }
        LocalDateTime now = nowSeoul();
        return applyLogRepository.saveAndFlush(WookExitApplyLogEntity.builder()
                .eventId(UUID.randomUUID().toString())
                .sessionId(sessionId)
                .branchId(branchId)
                .floorId(floorId)
                .zoneId(zoneId)
                .analysisVehicleId(analysisVehicleId)
                .trackId(trackId)
                .sourceSeq(sourceSeq)
                .sourceEventKey(sourceEventKey)
                .parkingRecordId(parkingRecordId)
                .vehicleId(vehicleId)
                .plateNumber(plateNumber)
                .seatId(seatId)
                .seatNo(seatNo)
                .detectedVideoTimeMs(detectedVideoTimeMs)
                .confidenceJson(confidenceJson)
                .version(1)
                .applyStatus(WookExitApplyLogEntity.STATUS_FAILED)
                .failureCode(truncate(failureCode, 80))
                .failureReason(truncate(failureReason, 500))
                .appliedAt(now)
                .updatedAt(now)
                .build());
    }

    /**
     * 단건 되돌리기:
     * - 분석 실행이 완전히 종료된 세션만 허용
     * - APPLIED 상태 + 권한 + expected_version 일치
     * - request_id 멱등 처리
     * - 최소 충돌 검사(다른 차량 점유, 최종 출차 여부, 반영 이후 상태 변경) -> 충돌 시 409
     * - 한 트랜잭션에서 ParkingRecord EXITING->PARKED, Seat EMPTY->OCCUPIED, Vehicle seat 복원, Log UNDONE
     */
    @Transactional
    public UndoExecutionResult undoAppliedEvent(
            LoginUser loginUser,
            String sessionId,
            String eventId,
            UndoRequest request,
            boolean workerStillRunning) {
        if (request == null) {
            throw WookExitException.badRequest("INVALID_REQUEST", "되돌리기 요청 본문이 필요합니다.");
        }
        String requestId = parseUuid(request.requestId(), "request_id");
        if (request.expectedVersion() == null || request.expectedVersion() < 1) {
            throw WookExitException.badRequest(
                    "INVALID_EXPECTED_VERSION", "expected_version은 1 이상의 정수여야 합니다.");
        }
        int expectedVersion = request.expectedVersion();

        WookExitSessionEntity session = sessionRepository.findById(sessionId)
                .orElseThrow(WookExitException::sessionNotFound);
        verifyAdminSessionOwnership(loginUser, session.getAdminId(), session.getBranchId());

        if (workerStillRunning || !session.isTerminal()) {
            throw WookExitException.conflict(
                    "SESSION_NOT_FINISHED", "분석 실행이 완전히 종료된 뒤에만 되돌릴 수 있습니다.");
        }

        WookExitApplyLogEntity logEntry = applyLogRepository
                .findBySessionIdAndEventIdForUpdate(sessionId, eventId)
                .orElseThrow(() -> WookExitException.notFound(
                        "EXIT_EVENT_NOT_FOUND", "해당 세션에서 DB 반영 로그를 찾을 수 없습니다."));

        // 1) request_id 멱등성 우선 검사
        if (logEntry.getUndoRequestId() != null && logEntry.getUndoRequestId().equals(requestId)) {
            if (logEntry.getUndoExpectedVersion() != null
                    && !logEntry.getUndoExpectedVersion().equals(expectedVersion)) {
                throw WookExitException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 request_id로 서로 다른 되돌리기 요청을 보낼 수 없습니다.");
            }
            UndoResponse replayed = buildUndoResponse(logEntry);
            return new UndoExecutionResult(replayed, false);
        }

        // 2) 상태 및 버전 검증
        if (WookExitApplyLogEntity.STATUS_UNDONE.equals(logEntry.getApplyStatus())) {
            throw WookExitException.conflict(
                    "ALREADY_UNDONE", "이미 되돌리기 완료된 이벤트입니다.");
        }
        if (!WookExitApplyLogEntity.STATUS_APPLIED.equals(logEntry.getApplyStatus())) {
            throw WookExitException.conflict(
                    "EVENT_NOT_APPLIED", "실제 반영(APPLIED) 상태인 로그만 되돌릴 수 있습니다.");
        }
        if (logEntry.getVersion() != expectedVersion) {
            throw new WookExitException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "VERSION_MISMATCH",
                    "이벤트 버전이 일치하지 않습니다. 최신 상태를 확인한 뒤 다시 시도해 주세요.",
                    sessionId,
                    Map.of("expected_version", expectedVersion, "current_version", logEntry.getVersion()));
        }

        // 3) Vehicle -> Seat -> ParkingRecord 순서로 비관적 잠금
        VehicleEntity vehicle = applyLogRepository.findVehicleByIdForUpdate(logEntry.getVehicleId())
                .orElseThrow(() -> WookExitException.conflict(
                        "VEHICLE_NOT_FOUND", "차량 정보를 찾을 수 없어 되돌릴 수 없습니다."));
        SeatEntity seat = seatRepository.findByIdForUpdate(logEntry.getSeatId())
                .orElseThrow(() -> WookExitException.conflict(
                        "SEAT_NOT_FOUND", "주차면 정보를 찾을 수 없어 되돌릴 수 없습니다."));
        ParkingRecordEntity record = applyLogRepository.findParkingRecordByIdForUpdate(logEntry.getParkingRecordId())
                .orElseThrow(() -> WookExitException.conflict(
                        "RECORD_NOT_FOUND", "주차 기록을 찾을 수 없어 되돌릴 수 없습니다."));

        // 4) 최소 충돌 검사 (충돌 시 409 반환, 절대 덮어쓰지 않음)
        UndoConflict conflict = detectUndoConflict(logEntry, record, seat, vehicle);
        if (conflict != null) {
            throw WookExitException.conflict(conflict.code(), conflict.reason());
        }

        // 5) 확정된 서버 현재 시각으로 원자적 복원
        LocalDateTime now = nowSeoul();

        record.setStatus(RecordStatus.PARKED);
        // entryTime, exitTime(NULL), seat, feeAmount, paymentState 유지
        parkingRecordRepository.saveAndFlush(record);

        seat.updateOccupancy(OccupancyStatus.OCCUPIED, now);
        // active(관리자 사용금지 설정) 유지
        seatRepository.saveAndFlush(seat);

        logEntry.setApplyStatus(WookExitApplyLogEntity.STATUS_UNDONE);
        logEntry.setVersion(logEntry.getVersion() + 1);
        logEntry.setUndoneAt(now);
        logEntry.setUpdatedAt(now);
        logEntry.setUndoRequestId(requestId);
        logEntry.setUndoExpectedVersion(expectedVersion);
        applyLogRepository.saveAndFlush(logEntry);

        int restored = applyLogRepository.restoreVehicleSeatIfUnlinked(logEntry.getVehicleId(), seat, now);
        if (restored != 1) {
            throw WookExitException.conflict(
                    "VEHICLE_STATE_CHANGED", "차량의 현재 주차면 상태가 변경되어 복원할 수 없습니다.");
        }

        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(session.getBranchId(), NotificationService.PARKING_CHANGED);
        }

        return new UndoExecutionResult(buildUndoResponse(logEntry), true);
    }

    @Transactional(readOnly = true)
    public List<ApplyLogItem> loadApplyLogsWithUndoStatus(
            WookExitSessionEntity session,
            boolean workerStillRunning) {
        List<WookExitApplyLogEntity> logs = applyLogRepository
                .findAllBySessionIdOrderByAppliedAtAscSourceSeqAsc(session.getSessionId());
        if (logs.isEmpty()) {
            return List.of();
        }
        boolean sessionFinished = !workerStillRunning && session.isTerminal();
        List<ApplyLogItem> items = new ArrayList<>(logs.size());
        for (WookExitApplyLogEntity entry : logs) {
            UndoEligibility eligibility = evaluateUndoEligibility(entry, sessionFinished);
            items.add(new ApplyLogItem(
                    entry.getEventId(),
                    entry.getVersion(),
                    entry.getApplyStatus(),
                    eligibility.canUndo(),
                    eligibility.blockReason(),
                    entry.getParkingRecordId(),
                    entry.getVehicleId(),
                    entry.getPlateNumber(),
                    entry.getSeatId(),
                    entry.getSeatNo(),
                    entry.getAnalysisVehicleId(),
                    entry.getTrackId(),
                    entry.getSourceSeq(),
                    entry.getDetectedVideoTimeMs(),
                    parseJsonQuietly(entry.getConfidenceJson()),
                    entry.getBeforeRecordStatus(),
                    entry.getAfterRecordStatus(),
                    entry.getBeforeSeatOccupancy(),
                    entry.getAfterSeatOccupancy(),
                    entry.getBeforeVehicleSeatId(),
                    entry.getAfterVehicleSeatId(),
                    toSeoulOffset(entry.getAppliedAt()),
                    toSeoulOffset(entry.getUndoneAt()),
                    entry.getFailureCode(),
                    entry.getFailureReason()));
        }
        return items;
    }

    private UndoEligibility evaluateUndoEligibility(WookExitApplyLogEntity entry, boolean sessionFinished) {
        if (WookExitApplyLogEntity.STATUS_UNDONE.equals(entry.getApplyStatus())) {
            return new UndoEligibility(false, "이미 되돌리기 완료된 이벤트입니다.");
        }
        if (!WookExitApplyLogEntity.STATUS_APPLIED.equals(entry.getApplyStatus())) {
            return new UndoEligibility(false, "DB 반영에 실패한 이벤트는 되돌릴 수 없습니다.");
        }
        if (!sessionFinished) {
            return new UndoEligibility(false, "분석 실행이 완전히 종료된 뒤에만 되돌릴 수 있습니다.");
        }
        if (entry.getParkingRecordId() == null || entry.getSeatId() == null || entry.getVehicleId() == null) {
            return new UndoEligibility(false, "복원에 필요한 기록·주차면·차량 식별자가 없습니다.");
        }
        ParkingRecordEntity record = parkingRecordRepository.findById(entry.getParkingRecordId()).orElse(null);
        SeatEntity seat = seatRepository.findById(entry.getSeatId()).orElse(null);
        VehicleEntity vehicle = vehicleRepository.findById(entry.getVehicleId()).orElse(null);
        if (record == null || seat == null || vehicle == null) {
            return new UndoEligibility(false, "연결된 주차 기록·주차면·차량 정보를 찾을 수 없습니다.");
        }
        UndoConflict conflict = detectUndoConflict(entry, record, seat, vehicle);
        if (conflict != null) {
            return new UndoEligibility(false, conflict.reason());
        }
        return new UndoEligibility(true, null);
    }

    private UndoConflict detectUndoConflict(
            WookExitApplyLogEntity logEntry,
            ParkingRecordEntity record,
            SeatEntity seat,
            VehicleEntity vehicle) {
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            return new UndoConflict("VEHICLE_ALREADY_EXITED", "해당 차량이 이미 최종 출차되어 되돌릴 수 없습니다.");
        }
        if (record.getStatus() != RecordStatus.EXITING
                || record.getSeat() == null
                || !record.getSeat().getSeatId().equals(logEntry.getSeatId())
                || !record.getVehicle().getVehicleId().equals(logEntry.getVehicleId())) {
            return new UndoConflict(
                    "RECORD_STATE_CHANGED",
                    "반영 이후 주차 기록 상태가 다른 작업으로 변경되어 되돌릴 수 없습니다.");
        }
        if (seat.isRetired()) {
            return new UndoConflict("SEAT_RETIRED", "해당 주차면이 배치 교체로 제외되어 되돌릴 수 없습니다.");
        }
        if (seat.getOccupancyStatus() != OccupancyStatus.EMPTY) {
            return new UndoConflict(
                    "SEAT_STATE_CHANGED",
                    "해당 주차면이 이미 점유 중이거나 상태가 변경되어 되돌릴 수 없습니다.");
        }
        List<ParkingRecordEntity> activeOnSeat = parkingRecordRepository.findOpenRecordsBySeat(logEntry.getSeatId());
        if (activeOnSeat != null && !activeOnSeat.isEmpty()) {
            return new UndoConflict(
                    "SEAT_OCCUPIED_BY_OTHER",
                    "다른 차량이 해당 주차면을 점유 중이어서 되돌릴 수 없습니다.");
        }
        List<VehicleEntity> linkedOnSeat = applyLogRepository.findVehiclesPointingToSeats(List.of(logEntry.getSeatId()));
        if (linkedOnSeat != null && !linkedOnSeat.isEmpty()) {
            return new UndoConflict(
                    "SEAT_OCCUPIED_BY_OTHER",
                    "다른 차량이 해당 주차면에 연결되어 있어 되돌릴 수 없습니다.");
        }
        if (vehicle.getSeat() != null) {
            return new UndoConflict(
                    "VEHICLE_STATE_CHANGED",
                    "해당 차량이 이미 다른 주차면에 연결되어 있어 되돌릴 수 없습니다.");
        }
        return null;
    }

    private UndoResponse buildUndoResponse(WookExitApplyLogEntity logEntry) {
        return new UndoResponse(
                logEntry.getSessionId(),
                logEntry.getEventId(),
                logEntry.getVersion(),
                logEntry.getApplyStatus(),
                toSeoulOffset(logEntry.getUndoneAt()),
                new RestoredDbState(
                        logEntry.getParkingRecordId(),
                        RecordStatus.PARKED.name(),
                        null,
                        logEntry.getSeatId(),
                        logEntry.getSeatNo(),
                        OccupancyStatus.OCCUPIED.name(),
                        logEntry.getVehicleId(),
                        logEntry.getPlateNumber(),
                        logEntry.getSeatId()));
    }

    private void publishAfterCommit(WookExitSeatAvailableEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(event);
                }
            });
        } else {
            eventPublisher.publishEvent(event);
        }
    }

    private ValidatedLayout validateLayout(
            Long zoneId,
            WookZoneLayoutV2Entity layoutEntity,
            Map<Long, SeatEntity> seatsById,
            Map<Long, String> canonicalById) {
        if (!zoneId.equals(layoutEntity.getZoneId())) {
            throw WookExitException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 zone_id가 요청 구역과 일치하지 않습니다.");
        }
        Integer refW = layoutEntity.getReferenceWidth();
        Integer refH = layoutEntity.getReferenceHeight();
        if (refW == null || refH == null || refW <= 0 || refH <= 0) {
            throw WookExitException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 기준 해상도(reference_width/height)가 올바르지 않습니다.");
        }
        String seatsJson = layoutEntity.getSeatsJson();
        if (seatsJson == null || seatsJson.isBlank()) {
            throw WookExitException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 주차면 좌표 정보가 비어 있습니다.");
        }
        JsonNode seatsNode;
        try {
            seatsNode = jsonMapper.readTree(seatsJson);
        } catch (JacksonException e) {
            throw WookExitException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치 JSON을 해석할 수 없습니다.");
        }
        if (!seatsNode.isArray() || seatsNode.isEmpty()) {
            throw WookExitException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 주차면 목록이 비어 있습니다.");
        }

        Map<Long, List<List<Double>>> polygonsBySeatId = new HashMap<>(seatsNode.size());
        Set<Long> seenSeatIds = new HashSet<>(seatsNode.size());
        for (JsonNode seatNode : seatsNode) {
            if (!seatNode.isObject()) {
                throw WookExitException.unprocessable(
                        "LAYOUT_MISMATCH", "등록된 배치의 주차면 항목 형식이 올바르지 않습니다.");
            }
            JsonNode seatIdNode = seatNode.path("seat_id");
            if (!seatIdNode.isIntegralNumber()) {
                throw WookExitException.unprocessable(
                        "LAYOUT_MISMATCH", "등록된 배치에 올바른 seat_id가 없습니다.");
            }
            long seatId = seatIdNode.asLong();
            SeatEntity expectedSeat = seatsById.get(seatId);
            if (expectedSeat == null) {
                throw WookExitException.unprocessable(
                        "LAYOUT_MISMATCH",
                        "등록된 배치에 현재 구역에 없는 주차면(seat_id=" + seatId + ")이 포함되어 있습니다.");
            }
            if (!seenSeatIds.add(seatId)) {
                throw WookExitException.unprocessable(
                        "LAYOUT_MISMATCH",
                        "등록된 배치에 중복된 주차면(seat_id=" + seatId + ")이 포함되어 있습니다.");
            }
            String layoutSeatNo = seatNode.path("seat_no").asString("");
            if (!expectedSeat.getSeatNo().equals(layoutSeatNo)) {
                throw WookExitException.unprocessable(
                        "LAYOUT_MISMATCH",
                        "등록된 배치의 주차면 번호가 현재 DB와 일치하지 않습니다(seat_id=" + seatId + ").");
            }
            JsonNode canonicalNode = seatNode.path("canonical_no");
            if (canonicalNode.isString() && !canonicalNode.asString().isBlank()) {
                if (!canonicalById.get(seatId).equals(canonicalNode.asString())) {
                    throw WookExitException.unprocessable(
                            "LAYOUT_MISMATCH",
                            "등록된 배치의 정규화 번호가 현재 DB와 일치하지 않습니다(seat_id=" + seatId + ").");
                }
            }
            List<List<Double>> polygon;
            try {
                polygon = WookLiveZoneContextService.validateNormalizedPolygon(seatId, seatNode.path("polygon"));
            } catch (IllegalArgumentException invalidPoly) {
                throw WookExitException.unprocessable("LAYOUT_MISMATCH", invalidPoly.getMessage());
            }
            polygonsBySeatId.put(seatId, polygon);
        }

        if (seenSeatIds.size() != seatsById.size()) {
            throw WookExitException.unprocessable(
                    "LAYOUT_MISMATCH",
                    "등록된 배치 주차면 개수(" + seenSeatIds.size() + ")가 현재 구역 DB 주차면 개수("
                            + seatsById.size() + ")와 일치하지 않습니다.");
        }

        List<Long> sortedSeatIds = new ArrayList<>(seenSeatIds);
        sortedSeatIds.sort(Comparator.comparing((Long id) -> canonicalById.get(id), WookExitPersistenceService::compareCanonical)
                .thenComparingLong(Long::longValue));

        return new ValidatedLayout(refW, refH, List.copyOf(sortedSeatIds), Map.copyOf(polygonsBySeatId));
    }

    private JsonNode parseJsonQuietly(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readTree(json);
        } catch (JacksonException e) {
            return null;
        }
    }

    public LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDateTime();
    }

    public static OffsetDateTime toSeoulOffset(LocalDateTime dt) {
        return dt == null ? null : dt.atZone(WookAdminConfig.SEOUL).toOffsetDateTime();
    }

    private static String parseUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw WookExitException.badRequest("INVALID_" + field.toUpperCase(), field + "가 필요합니다.");
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw WookExitException.badRequest("INVALID_" + field.toUpperCase(), field + "는 UUID 형식이어야 합니다.");
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return null;
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static int compareCanonical(String a, String b) {
        boolean aNum = DIGITS_ONLY.matcher(a).matches();
        boolean bNum = DIGITS_ONLY.matcher(b).matches();
        if (aNum && bNum) {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        }
        return a.compareTo(b);
    }

    private record ValidatedLayout(
            int referenceWidth,
            int referenceHeight,
            List<Long> sortedSeatIds,
            Map<Long, List<List<Double>>> polygonsBySeatId) {
    }

    private record UndoEligibility(boolean canUndo, String blockReason) {
    }

    private record UndoConflict(String code, String reason) {
    }

    /**
     * 기존 UNKNOWN 주차면을 트랜잭션과 행 잠금 조건 재검사로 정리한다.
     * - 정상적인 PARKED 미출차 1건 + 차량 연결 일치: OCCUPIED
     * - 물리적 점유 미출차(EXITING·종료 제외) 0건 + 차량 연결 0건: EMPTY
     * - 중복 기록, 차량 연결 충돌, 불명확 상태(ENTERED/NEEDS_CHECK 등): 자동 확정하지 않고 구체적 충돌 사유 반환
     */
    @Transactional
    public UnknownSeatReconcileReport reconcileUnknownSeats(Long zoneId) {
        List<SeatEntity> unknownSeats = applyLogRepository.findNonRetiredUnknownSeatsForUpdate(zoneId);
        if (unknownSeats == null || unknownSeats.isEmpty()) {
            return new UnknownSeatReconcileReport(0, 0, 0, 0, List.of(), List.of());
        }

        List<Long> seatIds = unknownSeats.stream().map(SeatEntity::getSeatId).toList();
        List<ParkingRecordEntity> activeOpenRecords = applyLogRepository.findPhysicallyOccupyingOpenRecordsBySeatIds(seatIds);
        List<VehicleEntity> linkedVehicles = applyLogRepository.findVehiclesPointingToSeats(seatIds);

        Map<Long, List<ParkingRecordEntity>> activeOpenBySeatId = new HashMap<>();
        Set<Long> parkedVehicleIds = new HashSet<>();
        if (activeOpenRecords != null) {
            for (ParkingRecordEntity r : activeOpenRecords) {
                if (r.getSeat() != null) {
                    activeOpenBySeatId.computeIfAbsent(r.getSeat().getSeatId(), k -> new ArrayList<>()).add(r);
                }
                if (r.getStatus() == RecordStatus.PARKED && r.getVehicle() != null) {
                    parkedVehicleIds.add(r.getVehicle().getVehicleId());
                }
            }
        }

        Map<Long, Long> parkedCountByVehicleId = new HashMap<>();
        if (!parkedVehicleIds.isEmpty()) {
            List<Object[]> counts = applyLogRepository.countOpenParkedRecordsByVehicleIds(parkedVehicleIds);
            if (counts != null) {
                for (Object[] row : counts) {
                    parkedCountByVehicleId.put((Long) row[0], ((Number) row[1]).longValue());
                }
            }
        }

        Map<Long, List<VehicleEntity>> vehiclesBySeatId = new HashMap<>();
        if (linkedVehicles != null) {
            for (VehicleEntity v : linkedVehicles) {
                if (v.getSeat() != null) {
                    vehiclesBySeatId.computeIfAbsent(v.getSeat().getSeatId(), k -> new ArrayList<>()).add(v);
                }
            }
        }

        List<ReconciledSeatItem> updatedItems = new ArrayList<>();
        List<UnknownSeatConflict> conflicts = new ArrayList<>();
        List<SeatEntity> seatsToSave = new ArrayList<>();
        int toOccupied = 0;
        int toEmpty = 0;

        for (SeatEntity seat : unknownSeats) {
            Long sid = seat.getSeatId();
            Long seatBranchId = seat.getZone().getFloor().getBranch().getBranchId();
            List<ParkingRecordEntity> opens = activeOpenBySeatId.getOrDefault(sid, List.of());
            List<VehicleEntity> linked = vehiclesBySeatId.getOrDefault(sid, List.of());

            if (opens.isEmpty() && linked.isEmpty()) {
                seat.updateOccupancy(OccupancyStatus.EMPTY, seat.getLastDetectedAt());
                seatsToSave.add(seat);
                updatedItems.add(new ReconciledSeatItem(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        OccupancyStatus.UNKNOWN.name(), OccupancyStatus.EMPTY.name(), null, null));
                toEmpty++;
                continue;
            }

            if (opens.size() > 1) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "DUPLICATE_OPEN_RECORDS",
                        "주차면 " + seat.getSeatNo() + "에 미출차 기록이 여러 건(" + opens.size() + "건) 존재해 자동 확정할 수 없습니다."));
                continue;
            }

            if (opens.isEmpty()) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "VEHICLE_LINK_WITHOUT_OPEN_RECORD",
                        "주차면 " + seat.getSeatNo() + "에 미출차 기록은 없으나 차량("
                                + linked.get(0).getPlateNumber() + ") 연결이 남아 있어 자동 확정할 수 없습니다."));
                continue;
            }

            ParkingRecordEntity open = opens.get(0);
            if (open.getStatus() != RecordStatus.PARKED) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "UNCLEAR_RECORD_STATUS",
                        "주차면 " + seat.getSeatNo() + "에 상태가 불명확한 미출차 기록(record_id="
                                + open.getRecordId() + ", status=" + open.getStatus() + ")이 있어 자동 확정할 수 없습니다."));
                continue;
            }
            if (!open.getBranch().getBranchId().equals(seatBranchId)) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "BRANCH_MISMATCH",
                        "주차면 " + seat.getSeatNo() + "의 PARKED 기록(record_id="
                                + open.getRecordId() + ") 지점이 주차면 지점과 다릅니다."));
                continue;
            }
            VehicleEntity vehicle = open.getVehicle();
            long vehicleParkedCount = parkedCountByVehicleId.getOrDefault(vehicle.getVehicleId(), 1L);
            if (vehicleParkedCount > 1L) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "DUPLICATE_VEHICLE_PARKED_RECORDS",
                        "차량(" + vehicle.getPlateNumber() + ")에 PARKED 미출차 기록이 여러 건("
                                + vehicleParkedCount + "건) 존재해 자동 확정할 수 없습니다."));
                continue;
            }
            if (vehicle.getSeat() == null || !vehicle.getSeat().getSeatId().equals(sid)) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "VEHICLE_SEAT_MISMATCH",
                        "PARKED 기록(record_id=" + open.getRecordId() + ") 차량(" + vehicle.getPlateNumber()
                                + ")의 현재 주차면(seat_id="
                                + (vehicle.getSeat() == null ? "null" : vehicle.getSeat().getSeatId())
                                + ")이 대상 주차면(seat_id=" + sid + ")과 일치하지 않습니다."));
                continue;
            }
            boolean otherVehicleLinked = linked.stream()
                    .anyMatch(v -> !v.getVehicleId().equals(vehicle.getVehicleId()));
            if (otherVehicleLinked) {
                conflicts.add(new UnknownSeatConflict(
                        sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                        "OTHER_VEHICLE_LINKED",
                        "주차면 " + seat.getSeatNo() + "에 다른 차량 연결이 함께 존재해 자동 확정할 수 없습니다."));
                continue;
            }

            seat.updateOccupancy(OccupancyStatus.OCCUPIED, seat.getLastDetectedAt());
            seatsToSave.add(seat);
            updatedItems.add(new ReconciledSeatItem(
                    sid, seat.getZone().getZoneId(), seat.getSeatNo(),
                    OccupancyStatus.UNKNOWN.name(), OccupancyStatus.OCCUPIED.name(),
                    open.getRecordId(), vehicle.getVehicleId()));
            toOccupied++;
        }

        if (!seatsToSave.isEmpty()) {
            seatRepository.saveAllAndFlush(seatsToSave);
        }

        return new UnknownSeatReconcileReport(
                unknownSeats.size(),
                toEmpty,
                toOccupied,
                conflicts.size(),
                List.copyOf(updatedItems),
                List.copyOf(conflicts));
    }

    public record ReconciledSeatItem(
            Long seatId,
            Long zoneId,
            String seatNo,
            String beforeOccupancy,
            String afterOccupancy,
            Long parkingRecordId,
            Long vehicleId) {
    }

    public record UnknownSeatConflict(
            Long seatId,
            Long zoneId,
            String seatNo,
            String code,
            String reason) {
    }

    public record UnknownSeatReconcileReport(
            int totalScanned,
            int updatedToEmpty,
            int updatedToOccupied,
            int conflictCount,
            List<ReconciledSeatItem> updatedItems,
            List<UnknownSeatConflict> conflicts) {
    }

    public record AuthorizedAdminBranch(Long adminId, Long branchId) {
    }

    public record AuthorizedExitZoneSnapshot(
            Long adminId,
            Long branchId,
            Long floorId,
            Long zoneId,
            String zoneName,
            ExitContext exitContext,
            Map<Long, ExitContextSeat> parkedSeatsBySeatId) {
    }

    public record ApplyDepartureCommand(
            String sessionId,
            Long branchId,
            Long floorId,
            Long zoneId,
            String analysisVehicleId,
            String trackId,
            long sourceSeq,
            String sourceEventKey,
            Long parkingRecordId,
            Long vehicleId,
            Long seatId,
            Long detectedVideoTimeMs,
            String confidenceJson) {
    }

    public record ApplyDepartureOutcome(boolean applied, boolean duplicate, WookExitApplyLogEntity log) {
        public static ApplyDepartureOutcome applied(WookExitApplyLogEntity log) {
            return new ApplyDepartureOutcome(true, false, log);
        }

        public static ApplyDepartureOutcome duplicate(WookExitApplyLogEntity log) {
            return new ApplyDepartureOutcome(false, true, log);
        }
    }

    public record UndoExecutionResult(UndoResponse response, boolean newlyUndone) {
    }

    public record SessionMilestoneUpdate(
            String sessionId,
            String status,
            String vehiclesJson,
            Integer processedFrames,
            Integer totalFrames,
            Long processedUntilMs,
            Long durationMs,
            Long lastEventSeq,
            boolean updateError,
            String errorCode,
            String errorMessage,
            String timelinePath,
            Long timelineSizeBytes,
            LocalDateTime mediaExpiresAt,
            boolean finished) {
    }
}
