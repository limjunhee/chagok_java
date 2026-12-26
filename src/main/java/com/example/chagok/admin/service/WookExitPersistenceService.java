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
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContext;
import com.example.chagok.admin.model.dto.WookExitDtos.ExitContextSeat;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookParkingManagementRepository;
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

/**
 * 출차 분석(주차면 이탈 관리) DB 조회 및 수동 저장 전용 서비스.
 * - 별도 출차 세션/로그 테이블 없이 기존 parking_record, parking_seat, vehicle, parking_zone_layout만 사용한다.
 * - 수동 저장 시 한 트랜잭션에서 PARKED -> EXITING, OCCUPIED -> EMPTY, vehicle.seat 해제를 반영한다.
 */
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
    private final WookParkingManagementRepository managementRepository;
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

        List<ParkingRecordEntity> activeOpenRecords = managementRepository.findOpenRecordsBySeatIds(seatIds);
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

        List<VehicleEntity> linkedVehicles = managementRepository.findVehiclesPointingToSeats(seatIds);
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
                            "차량(" + plate + ")의 현재 연결 주차면이 PARKED 기록의 주차면(seat_id=" + seatId + ")과 일치하지 않습니다.");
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

    /**
     * 수동 저장 트랜잭션:
     * - ParkingRecord: PARKED -> EXITING (exitTime=NULL, entryTime, seat 이력 유지)
     * - Seat: OCCUPIED -> EMPTY (active 설정 유지)
     * - Vehicle: 현재 seat 연결 해제
     */
    @Transactional
    public ManualSaveResult saveManualDeparture(ManualDepartureCommand cmd) {
        VehicleEntity vehicle = vehicleRepository.findByIdForUpdate(cmd.vehicleId())
                .orElseThrow(() -> WookExitException.conflict(
                        "VEHICLE_NOT_FOUND", "차량 정보를 찾을 수 없습니다(vehicle_id=" + cmd.vehicleId() + ")."));
        SeatEntity seat = seatRepository.findByIdForUpdate(cmd.seatId())
                .orElseThrow(() -> WookExitException.conflict(
                        "SEAT_NOT_FOUND", "주차면 정보를 찾을 수 없습니다(seat_id=" + cmd.seatId() + ")."));
        ParkingRecordEntity record = managementRepository.findRecordByIdForUpdate(cmd.parkingRecordId())
                .orElseThrow(() -> WookExitException.conflict(
                        "RECORD_NOT_FOUND", "주차 기록을 찾을 수 없습니다(record_id=" + cmd.parkingRecordId() + ")."));

        if (!record.getBranch().getBranchId().equals(cmd.branchId())
                || !record.getVehicle().getVehicleId().equals(cmd.vehicleId())
                || record.getSeat() == null
                || !record.getSeat().getSeatId().equals(cmd.seatId())) {
            throw WookExitException.conflict(
                    "RECORD_RELATION_MISMATCH",
                    "주차 기록의 지점·차량·주차면 관계가 초기 스냅샷과 일치하지 않습니다.");
        }
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            throw WookExitException.conflict("RECORD_ALREADY_EXITED", "해당 주차 기록은 이미 최종 출차 완료 상태입니다.");
        }
        if (record.getStatus() != RecordStatus.PARKED) {
            throw WookExitException.conflict(
                    "RECORD_NOT_PARKED",
                    "해당 주차 기록이 PARKED 상태가 아니므로 저장할 수 없습니다(현재=" + record.getStatus() + ").");
        }
        if (!seat.getZone().getZoneId().equals(cmd.zoneId())
                || !seat.getZone().getFloor().getFloorId().equals(cmd.floorId())
                || !seat.getZone().getFloor().getBranch().getBranchId().equals(cmd.branchId())) {
            throw WookExitException.conflict("SEAT_SCOPE_MISMATCH", "주차면의 구역·층·지점 소속이 세션과 일치하지 않습니다.");
        }
        if (seat.getOccupancyStatus() != OccupancyStatus.OCCUPIED) {
            throw WookExitException.conflict(
                    "SEAT_NOT_OCCUPIED",
                    "주차면 점유 상태가 OCCUPIED가 아니므로 저장할 수 없습니다(현재=" + seat.getOccupancyStatus() + ").");
        }
        Long beforeVehicleSeatId = vehicle.getSeat() == null ? null : vehicle.getSeat().getSeatId();
        if (beforeVehicleSeatId != null && !beforeVehicleSeatId.equals(cmd.seatId())) {
            throw WookExitException.conflict(
                    "VEHICLE_LINKED_TO_OTHER_SEAT",
                    "차량이 다른 주차면(seat_id=" + beforeVehicleSeatId + ")에 연결되어 있어 변경할 수 없습니다.");
        }
        List<VehicleEntity> linkedToSeat = managementRepository.findVehiclesPointingToSeats(List.of(cmd.seatId()));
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

        LocalDateTime now = nowSeoul();
        String eventId = UUID.randomUUID().toString();

        record.setStatus(RecordStatus.EXITING);
        parkingRecordRepository.saveAndFlush(record);

        seat.updateOccupancy(OccupancyStatus.EMPTY, now);
        seatRepository.saveAndFlush(seat);

        if (beforeVehicleSeatId != null) {
            int updated = managementRepository.clearVehicleSeatIfMatching(cmd.vehicleId(), cmd.seatId(), now);
            if (updated != 1) {
                throw WookExitException.conflict(
                        "VEHICLE_SEAT_UNLINK_CONFLICT", "차량의 현재 주차면 연결 상태가 변경되어 해제할 수 없습니다.");
            }
        }

        publishAfterCommit(new WookExitSeatAvailableEvent(
                cmd.seatId(),
                seat.getSeatNo(),
                cmd.branchId(),
                cmd.floorId(),
                cmd.zoneId(),
                cmd.sessionId(),
                eventId,
                cmd.parkingRecordId(),
                cmd.vehicleId(),
                now));

        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(cmd.branchId(), NotificationService.PARKING_CHANGED);
        }

        return new ManualSaveResult(
                eventId,
                seat.getSeatNo(),
                vehicle.getPlateNumber(),
                beforeVehicleSeatId,
                now);
    }

    public LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDateTime();
    }

    public static OffsetDateTime toSeoulOffset(LocalDateTime dt) {
        return dt == null ? null : dt.atZone(WookAdminConfig.SEOUL).toOffsetDateTime();
    }

    private void publishAfterCommit(Object domainEvent) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(domainEvent);
                }
            });
        } else {
            eventPublisher.publishEvent(domainEvent);
        }
    }

    private ValidatedLayout validateLayout(
            Long zoneId,
            WookZoneLayoutV2Entity layoutEntity,
            Map<Long, SeatEntity> seatsById,
            Map<Long, String> canonicalById) {
        if (layoutEntity.getReferenceWidth() == null || layoutEntity.getReferenceWidth() <= 0
                || layoutEntity.getReferenceHeight() == null || layoutEntity.getReferenceHeight() <= 0) {
            throw WookExitException.unprocessable(
                    "LAYOUT_INVALID", "등록된 주차면 배치의 기준 해상도 정보가 올바르지 않습니다.");
        }
        JsonNode seatsNode;
        try {
            seatsNode = jsonMapper.readTree(layoutEntity.getSeatsJson());
        } catch (JacksonException e) {
            throw WookExitException.unprocessable("LAYOUT_INVALID", "등록된 주차면 배치 JSON을 해석할 수 없습니다.");
        }
        if (seatsNode == null || !seatsNode.isArray() || seatsNode.isEmpty()) {
            throw WookExitException.unprocessable("LAYOUT_INVALID", "등록된 주차면 배치에 주차면 좌표가 없습니다.");
        }

        Map<Long, List<List<Double>>> polygonsBySeatId = new HashMap<>(seatsById.size());
        for (JsonNode item : seatsNode) {
            if (!item.isObject() || !item.path("seat_id").isIntegralNumber()) {
                throw WookExitException.unprocessable(
                        "LAYOUT_INVALID", "주차면 배치 항목에 유효한 seat_id가 없습니다.");
            }
            long seatId = item.path("seat_id").asLong();
            if (!seatsById.containsKey(seatId)) {
                throw WookExitException.unprocessable(
                        "LAYOUT_SEAT_MISMATCH",
                        "등록된 배치에 현재 구역에 존재하지 않는 seat_id(" + seatId + ")가 포함되어 있습니다.");
            }
            if (polygonsBySeatId.containsKey(seatId)) {
                throw WookExitException.unprocessable(
                        "LAYOUT_INVALID", "등록된 배치에 중복된 seat_id(" + seatId + ")가 있습니다.");
            }
            List<List<Double>> polygon = parseNormalizedPolygon(seatId, item.path("polygon"));
            polygonsBySeatId.put(seatId, polygon);
        }

        if (polygonsBySeatId.size() != seatsById.size()) {
            throw WookExitException.unprocessable(
                    "LAYOUT_SEAT_MISMATCH",
                    "등록된 주차면 배치 개수(" + polygonsBySeatId.size()
                            + ")가 구역의 실제 주차면 개수(" + seatsById.size() + ")와 일치하지 않습니다.");
        }

        List<Long> sortedSeatIds = new ArrayList<>(seatsById.keySet());
        sortedSeatIds.sort(Comparator.comparing(
                        (Long id) -> canonicalById.get(id),
                        WookExitPersistenceService::compareCanonical)
                .thenComparing(Long::longValue));

        return new ValidatedLayout(
                layoutEntity.getReferenceWidth(),
                layoutEntity.getReferenceHeight(),
                polygonsBySeatId,
                List.copyOf(sortedSeatIds));
    }

    private static List<List<Double>> parseNormalizedPolygon(long seatId, JsonNode polyNode) {
        if (polyNode == null || !polyNode.isArray() || polyNode.size() < 3) {
            throw WookExitException.unprocessable(
                    "LAYOUT_INVALID", "seat_id=" + seatId + "의 polygon은 최소 3개의 꼭짓점이 필요합니다.");
        }
        List<List<Double>> points = new ArrayList<>(polyNode.size());
        for (JsonNode pt : polyNode) {
            if (!pt.isArray() || pt.size() != 2 || !pt.get(0).isNumber() || !pt.get(1).isNumber()) {
                throw WookExitException.unprocessable(
                        "LAYOUT_INVALID", "seat_id=" + seatId + "의 polygon 좌표 형식이 올바르지 않습니다.");
            }
            double x = pt.get(0).asDouble();
            double y = pt.get(1).asDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0.0 || x > 1.0 || y < 0.0 || y > 1.0) {
                throw WookExitException.unprocessable(
                        "LAYOUT_INVALID", "seat_id=" + seatId + "의 polygon은 [0, 1] 범위의 정규화 좌표여야 합니다.");
            }
            points.add(List.of(x, y));
        }
        return List.copyOf(points);
    }

    private static int compareCanonical(String a, String b) {
        boolean aNum = DIGITS_ONLY.matcher(a).matches();
        boolean bNum = DIGITS_ONLY.matcher(b).matches();
        if (aNum && bNum) {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        }
        return a.compareTo(b);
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

    public record ManualDepartureCommand(
            String sessionId,
            Long branchId,
            Long floorId,
            Long zoneId,
            Long parkingRecordId,
            Long vehicleId,
            Long seatId) {
    }

    public record ManualSaveResult(
            String eventId,
            String seatNo,
            String plateNumber,
            Long beforeVehicleSeatId,
            LocalDateTime appliedAt) {
    }

    private record ValidatedLayout(
            int referenceWidth,
            int referenceHeight,
            Map<Long, List<List<Double>>> polygonsBySeatId,
            List<Long> sortedSeatIds) {
    }
}
