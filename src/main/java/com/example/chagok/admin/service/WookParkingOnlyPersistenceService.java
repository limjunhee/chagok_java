package com.example.chagok.admin.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SeatListResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.ContextSeat;
import com.example.chagok.admin.model.dto.WookV2Dtos.ZoneLayout;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.dto.SeatDto;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookParkingOnlyPersistenceService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Set<Long> ALLOWED_BRANCH_IDS = Set.of(1L, 2L, 3L);
    private static final Pattern DIGITS_ONLY = Pattern.compile("[0-9]+");

    private final AccessChecker accessChecker;
    private final BranchRepository branchRepository;
    private final FloorRepository floorRepository;
    private final ZoneRepository zoneRepository;
    private final SeatRepository seatRepository;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final WookZoneLayoutV2Repository zoneLayoutRepository;
    private final WookParkingOnlyRepository wookParkingOnlyRepository;
    private final JsonMapper jsonMapper;

    @Transactional(readOnly = true)
    public Long requireAdminId(LoginUser loginUser) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        return admin.getAdminId();
    }

    @Transactional(readOnly = true)
    public AuthorizedAdminBranch resolveAuthorizedAdminBranch(LoginUser loginUser, Long requestedBranchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long effectiveBranchId = requestedBranchId != null
                ? requestedBranchId
                : admin.getBranch().getBranchId();
        requireAllowedBranch(effectiveBranchId);
        return new AuthorizedAdminBranch(admin.getAdminId(), effectiveBranchId);
    }

    @Transactional(readOnly = true)
    public List<FloorDto> getFloors(LoginUser loginUser, Long branchId) {
        accessChecker.findAdmin(loginUser);
        requireAllowedBranch(branchId);
        return floorRepository.findAllByBranch_BranchIdOrderByFloorOrderAsc(branchId).stream()
                .map(FloorDto::entityToDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ZoneDto> getZones(LoginUser loginUser, Long branchId, Long floorId) {
        accessChecker.findAdmin(loginUser);
        requireAllowedBranch(branchId);
        requireFloorInBranch(branchId, floorId);
        return zoneRepository.findAllByFloor_FloorId(floorId).stream()
                .sorted(Comparator.comparing(ZoneEntity::getZoneId))
                .map(ZoneDto::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public SeatListResponse getSeats(LoginUser loginUser, Long branchId, Long floorId, Long zoneId) {
        accessChecker.findAdmin(loginUser);
        requireAllowedBranch(branchId);
        requireFloorInBranch(branchId, floorId);
        ZoneEntity zone = requireZoneInFloor(branchId, floorId, zoneId);

        List<SeatEntity> seatEntities = loadSortedZoneSeats(zoneId, zone.getZoneName());
        List<ParkingRecordEntity> openRecords = wookParkingOnlyRepository.findOpenRecordsByZone(
                branchId, floorId, zoneId);
        Set<Long> occupied = computeOccupiedSeatIds(zoneId, seatEntities, openRecords);

        List<SeatDto> seatDtos = seatEntities.stream()
                .map(SeatDto::from)
                .toList();
        List<ParkingRecordDto> occupiedRecords = openRecords.stream()
                .map(ParkingRecordDto::entityToDto)
                .toList();
        return new SeatListResponse(seatDtos, List.copyOf(occupied), occupiedRecords);
    }

    @Transactional(readOnly = true)
    public ZoneAnalysisContext loadZoneAnalysisContext(
            LoginUser loginUser, Long branchId, Long floorId, Long zoneId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        requireAllowedBranch(branchId);
        requireFloorInBranch(branchId, floorId);
        ZoneEntity zone = requireZoneInFloor(branchId, floorId, zoneId);

        List<SeatEntity> seatEntities = loadSortedZoneSeats(zoneId, zone.getZoneName());
        if (seatEntities.isEmpty()) {
            throw WookParkingOnlyApiException.badRequest("EMPTY_ZONE_SEATS", "해당 구역에 등록된 주차면이 없습니다.");
        }

        List<ContextSeat> contextSeats = new ArrayList<>(seatEntities.size());
        Set<String> seenCanonical = new HashSet<>();
        Map<Long, ContextSeat> seatsById = new LinkedHashMap<>();
        for (SeatEntity seat : seatEntities) {
            String canonical = WookPersistenceV2Service.canonicalSeatNo(seat.getSeatNo(), zone.getZoneName());
            if (!seenCanonical.add(canonical)) {
                throw WookParkingOnlyApiException.conflict(
                        "DUPLICATE_CANONICAL_SEAT_NO",
                        "구역 내 정규화 주차면 번호(" + canonical + ")가 중복되어 분석을 시작할 수 없습니다.");
            }
            ContextSeat contextSeat = new ContextSeat(seat.getSeatId(), seat.getSeatNo(), canonical);
            contextSeats.add(contextSeat);
            seatsById.put(seat.getSeatId(), contextSeat);
        }

        ZoneLayout storedLayout = loadValidStoredLayout(zoneId, seatsById);
        return new ZoneAnalysisContext(
                admin.getAdminId(),
                branchId,
                floorId,
                zoneId,
                zone.getZoneName(),
                List.copyOf(contextSeats),
                storedLayout);
    }

    @Transactional(readOnly = true)
    public List<ResolvedAnalysisRow> resolveAnalysisResults(
            Long zoneId, String zoneName, List<RawAnalysisResult> rawResults) {
        List<SeatEntity> zoneSeats = seatRepository.findAllByZone_ZoneId(zoneId);
        Map<Long, SeatEntity> seatsById = new HashMap<>(zoneSeats.size());
        Map<String, List<SeatEntity>> seatsByExactNo = new HashMap<>();
        Map<String, List<SeatEntity>> seatsByCanonicalNo = new HashMap<>();

        for (SeatEntity seat : zoneSeats) {
            seatsById.put(seat.getSeatId(), seat);
            String exactKey = seat.getSeatNo().trim().toUpperCase(Locale.ROOT);
            seatsByExactNo.computeIfAbsent(exactKey, k -> new ArrayList<>()).add(seat);
            String canonicalKey = WookPersistenceV2Service.canonicalSeatNo(seat.getSeatNo(), zoneName);
            seatsByCanonicalNo.computeIfAbsent(canonicalKey, k -> new ArrayList<>()).add(seat);
        }

        Set<Long> occupiedSeatIds = computeOccupiedSeatIds(zoneId, zoneSeats);
        List<ResolvedAnalysisRow> resolved = new ArrayList<>(rawResults.size());
        Set<String> seenVehicleIds = new HashSet<>();

        for (int i = 0; i < rawResults.size(); i++) {
            RawAnalysisResult raw = rawResults.get(i);
            String vehicleId = (raw.analysisVehicleId() == null || raw.analysisVehicleId().isBlank())
                    ? "v-" + (i + 1)
                    : raw.analysisVehicleId().trim();
            if (!seenVehicleIds.add(vehicleId)) {
                continue;
            }
            String parkingStatus = (raw.parkingStatus() == null || raw.parkingStatus().isBlank())
                    ? "UNKNOWN"
                    : raw.parkingStatus().trim().toUpperCase(Locale.ROOT);

            SeatResolution seatResolution = resolveSingleSeat(
                    raw, zoneName, seatsById, seatsByExactNo, seatsByCanonicalNo);

            if (!"PARKED".equals(parkingStatus)) {
                SeatEntity seat = seatResolution.seat();
                resolved.add(new ResolvedAnalysisRow(
                        vehicleId,
                        seat == null ? null : seat.getSeatId(),
                        seat == null ? null : seat.getSeatNo(),
                        parkingStatus,
                        "주차 완료(PARKED) 상태가 아니므로 저장할 수 없습니다.",
                        true,
                        "주차 완료(PARKED) 상태가 아니므로 저장할 수 없습니다.",
                        raw.videoTimeSec()));
                continue;
            }

            if (seatResolution.seat() == null) {
                resolved.add(new ResolvedAnalysisRow(
                        vehicleId,
                        null,
                        null,
                        parkingStatus,
                        seatResolution.errorReason(),
                        true,
                        seatResolution.errorReason(),
                        raw.videoTimeSec()));
                continue;
            }

            SeatEntity seat = seatResolution.seat();
            if (seat.isRetired() || !seat.isActive() || !seat.getZone().isActive() || !seat.getZone().getFloor().isActive()) {
                String reason = seat.isRetired() ? "배치 교체로 제외된 주차면입니다." : "비활성화된 주차면입니다.";
                resolved.add(new ResolvedAnalysisRow(
                        vehicleId,
                        seat.getSeatId(),
                        seat.getSeatNo(),
                        parkingStatus,
                        reason,
                        true,
                        reason,
                        raw.videoTimeSec()));
                continue;
            }

            boolean currentlyOccupied = occupiedSeatIds.contains(seat.getSeatId());
            resolved.add(new ResolvedAnalysisRow(
                    vehicleId,
                    seat.getSeatId(),
                    seat.getSeatNo(),
                    parkingStatus,
                    null,
                    currentlyOccupied,
                    currentlyOccupied ? "이미 점유 중인 주차면입니다." : null,
                    raw.videoTimeSec()));
        }

        return resolved;
    }

    @Transactional(readOnly = true)
    public Set<Long> findOccupiedSeatIds(Long zoneId) {
        List<SeatEntity> zoneSeats = seatRepository.findAllByZone_ZoneId(zoneId);
        return computeOccupiedSeatIds(zoneId, zoneSeats);
    }

    @Transactional
    public ParkingRecordDto saveParkingRecord(
            Long branchId,
            Long floorId,
            Long zoneId,
            Long seatId,
            String normalizedPlate,
            LocalDateTime entryTime) {
        requireAllowedBranch(branchId);

        // 1) 기존 차량이 있으면 행 잠금 후 모든 지점의 미출차 기록 여부를 먼저 검사한다.
        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpaceForUpdate(normalizedPlate).orElse(null);
        if (vehicle != null && wookParkingOnlyRepository.existsOpenRecordByVehicleId(vehicle.getVehicleId())) {
            throw WookParkingOnlyApiException.vehicleAlreadyParked(vehicle.getPlateNumber());
        }

        // 2) 대상 주차면을 비관적 잠금으로 조회해 제외 여부·소속 관계·활성 여부·최신 점유 상태를 검사한다.
        SeatEntity targetSeat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> WookParkingOnlyApiException.badRequest("INVALID_SEAT", "주차면을 찾을 수 없습니다."));
        if (targetSeat.isRetired()
                || !targetSeat.getZone().getZoneId().equals(zoneId)
                || !targetSeat.getZone().getFloor().getFloorId().equals(floorId)
                || !targetSeat.getZone().getFloor().getBranch().getBranchId().equals(branchId)) {
            throw WookParkingOnlyApiException.badRequest(
                    "INVALID_SEAT", "주차면이 세션의 지점·층·구역과 일치하지 않거나 배치 교체로 제외되었습니다.");
        }
        if (!targetSeat.isActive()
                || !targetSeat.getZone().isActive()
                || !targetSeat.getZone().getFloor().isActive()) {
            throw WookParkingOnlyApiException.badRequest("INACTIVE_SEAT", "비활성화된 주차면에는 저장할 수 없습니다.");
        }
        Long existingVehicleId = vehicle == null ? -1L : vehicle.getVehicleId();
        if (targetSeat.getOccupancyStatus() == OccupancyStatus.OCCUPIED
                || wookParkingOnlyRepository.existsOpenRecordBySeatId(seatId)
                || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(seatId, existingVehicleId)) {
            throw WookParkingOnlyApiException.seatOccupied(targetSeat.getSeatNo());
        }

        // 3) 신규 차량이면 vehicleSize=null, vehicleType=NORMAL로 생성한다.
        if (vehicle == null) {
            vehicle = vehicleRepository.saveAndFlush(
                    new VehicleEntity(normalizedPlate, null, VehicleType.NORMAL));
        }
        Long vehicleId = vehicle.getVehicleId();

        // 4) 차량의 현재 seat_id를 JPQL로 갱신하고 영속성 컨텍스트를 동기화한다.
        LocalDateTime now = LocalDateTime.now(SEOUL);
        int updatedCount = wookParkingOnlyRepository.updateVehicleSeat(vehicleId, targetSeat, now);
        if (updatedCount != 1) {
            throw new IllegalStateException("차량의 현재 주차면 갱신에 실패했습니다.");
        }

        // clearAutomatically=true 이후 최신 관리 엔티티를 다시 조회한다 (PostgreSQL 행 잠금은 트랜잭션 종료까지 유지).
        BranchEntity managedBranch = branchRepository.findById(branchId)
                .orElseThrow(() -> WookParkingOnlyApiException.badRequest("INVALID_BRANCH", "지점을 찾을 수 없습니다."));
        SeatEntity managedSeat = seatRepository.findById(seatId)
                .orElseThrow(() -> WookParkingOnlyApiException.badRequest("INVALID_SEAT", "주차면을 찾을 수 없습니다."));
        VehicleEntity managedVehicle = vehicleRepository.findById(vehicleId)
                .orElseThrow(() -> new IllegalStateException("차량을 다시 조회하지 못했습니다."));

        // 5) 기존 ParkingRecordEntity로 신규 PARKED 기록을 생성한다.
        ParkingRecordEntity newRecord = ParkingRecordEntity.builder()
                .branch(managedBranch)
                .seat(managedSeat)
                .vehicle(managedVehicle)
                .entryTime(entryTime)
                .exitTime(null)
                .status(RecordStatus.PARKED)
                .build();
        ParkingRecordEntity savedRecord = parkingRecordRepository.saveAndFlush(newRecord);

        // 6) 해당 주차면을 OCCUPIED로 반영한다.
        managedSeat.updateOccupancy(OccupancyStatus.OCCUPIED, now);
        seatRepository.saveAndFlush(managedSeat);

        return ParkingRecordDto.entityToDto(savedRecord);
    }

    @Transactional(readOnly = true)
    public WookParkingOnlyApiException classifySaveConflict(Long seatId, String normalizedPlate) {
        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpace(normalizedPlate).orElse(null);
        if (vehicle != null && wookParkingOnlyRepository.existsOpenRecordByVehicleId(vehicle.getVehicleId())) {
            return WookParkingOnlyApiException.vehicleAlreadyParked(vehicle.getPlateNumber());
        }
        SeatEntity seat = seatRepository.findById(seatId).orElse(null);
        if (seat != null && (seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED
                || wookParkingOnlyRepository.existsOpenRecordBySeatId(seatId))) {
            return WookParkingOnlyApiException.seatOccupied(seat.getSeatNo());
        }
        return WookParkingOnlyApiException.conflict("SAVE_CONFLICT", "동시 저장 충돌이 발생했습니다. 다시 시도해 주세요.");
    }

    private BranchEntity requireAllowedBranch(Long branchId) {
        if (branchId == null || !ALLOWED_BRANCH_IDS.contains(branchId)) {
            throw WookParkingOnlyApiException.badRequest(
                    "INVALID_BRANCH", "허용된 지점(강남점=1, 판교점=2, 부산점=3)만 선택할 수 있습니다.");
        }
        return branchRepository.findById(branchId)
                .orElseThrow(() -> WookParkingOnlyApiException.badRequest("INVALID_BRANCH", "지점을 찾을 수 없습니다."));
    }

    private FloorEntity requireFloorInBranch(Long branchId, Long floorId) {
        if (floorId == null) {
            throw WookParkingOnlyApiException.badRequest("INVALID_FLOOR", "floorId가 필요합니다.");
        }
        FloorEntity floor = floorRepository.findById(floorId)
                .orElseThrow(() -> WookParkingOnlyApiException.badRequest("INVALID_FLOOR", "층을 찾을 수 없습니다."));
        if (!floor.getBranch().getBranchId().equals(branchId)) {
            throw WookParkingOnlyApiException.badRequest("INVALID_FLOOR", "선택한 지점에 속한 층이 아닙니다.");
        }
        return floor;
    }

    private ZoneEntity requireZoneInFloor(Long branchId, Long floorId, Long zoneId) {
        if (zoneId == null) {
            throw WookParkingOnlyApiException.badRequest("INVALID_ZONE", "zoneId가 필요합니다.");
        }
        ZoneEntity zone = zoneRepository.findById(zoneId)
                .orElseThrow(() -> WookParkingOnlyApiException.badRequest("INVALID_ZONE", "구역을 찾을 수 없습니다."));
        if (!zone.getFloor().getFloorId().equals(floorId)
                || !zone.getFloor().getBranch().getBranchId().equals(branchId)) {
            throw WookParkingOnlyApiException.badRequest("INVALID_ZONE", "선택한 지점·층에 속한 구역이 아닙니다.");
        }
        return zone;
    }

    private List<SeatEntity> loadSortedZoneSeats(Long zoneId, String zoneName) {
        List<SeatEntity> seats = new ArrayList<>(seatRepository.findAllByZone_ZoneId(zoneId));
        seats.sort(Comparator.comparing(
                        (SeatEntity s) -> WookPersistenceV2Service.canonicalSeatNo(s.getSeatNo(), zoneName),
                        WookParkingOnlyPersistenceService::compareCanonical)
                .thenComparing(SeatEntity::getSeatId));
        return seats;
    }

    private Set<Long> computeOccupiedSeatIds(Long zoneId, List<SeatEntity> zoneSeats) {
        return computeOccupiedSeatIds(zoneId, zoneSeats, null);
    }

    private Set<Long> computeOccupiedSeatIds(
            Long zoneId, List<SeatEntity> zoneSeats, List<ParkingRecordEntity> prefetchedOpenRecords) {
        Set<Long> validZoneSeatIds = new HashSet<>(zoneSeats.size());
        Set<Long> occupied = new LinkedHashSet<>();
        for (SeatEntity seat : zoneSeats) {
            validZoneSeatIds.add(seat.getSeatId());
            if (seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                occupied.add(seat.getSeatId());
            }
        }
        if (prefetchedOpenRecords != null) {
            for (ParkingRecordEntity record : prefetchedOpenRecords) {
                if (record.getSeat() != null) {
                    Long openSeatId = record.getSeat().getSeatId();
                    if (openSeatId != null && validZoneSeatIds.contains(openSeatId)) {
                        occupied.add(openSeatId);
                    }
                }
            }
            return occupied;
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

    private SeatResolution resolveSingleSeat(
            RawAnalysisResult raw,
            String zoneName,
            Map<Long, SeatEntity> seatsById,
            Map<String, List<SeatEntity>> seatsByExactNo,
            Map<String, List<SeatEntity>> seatsByCanonicalNo) {
        if (raw.hasInvalidSeatEntry()) {
            return SeatResolution.error("주차면 정보가 올바르지 않습니다.");
        }
        List<Long> seatIds = raw.seatIds();
        List<String> seatNos = raw.seatNos();

        if (seatIds.size() > 1 || seatNos.size() > 1) {
            return SeatResolution.error("다중 주차면으로 판정되어 저장할 수 없습니다.");
        }

        if (seatIds.size() == 1) {
            Long seatId = seatIds.get(0);
            SeatEntity seat = seatsById.get(seatId);
            if (seat == null) {
                return SeatResolution.error("해당 구역에 등록되지 않은 주차면입니다.");
            }
            if (seatNos.size() == 1) {
                String providedNo = seatNos.get(0).trim();
                if (!seat.getSeatNo().trim().equals(providedNo)) {
                    return SeatResolution.error("주차면 ID와 번호가 일치하지 않습니다.");
                }
            }
            return SeatResolution.matched(seat);
        }

        if (seatNos.size() == 1) {
            String providedNo = seatNos.get(0).trim();
            List<SeatEntity> exactMatches = seatsByExactNo.getOrDefault(
                    providedNo.toUpperCase(Locale.ROOT), List.of());
            if (exactMatches.size() == 1) {
                return SeatResolution.matched(exactMatches.get(0));
            }
            if (exactMatches.size() > 1) {
                return SeatResolution.error("주차면 번호가 구역 내에서 유일하게 식별되지 않습니다.");
            }
            String canonical = WookPersistenceV2Service.canonicalSeatNo(providedNo, zoneName);
            List<SeatEntity> canonicalMatches = seatsByCanonicalNo.getOrDefault(canonical, List.of());
            if (canonicalMatches.size() == 1) {
                return SeatResolution.matched(canonicalMatches.get(0));
            }
            if (canonicalMatches.size() > 1) {
                return SeatResolution.error("주차면 번호가 구역 내에서 유일하게 식별되지 않습니다.");
            }
            return SeatResolution.error("해당 구역에 등록되지 않은 주차면입니다.");
        }

        return SeatResolution.error("확정된 주차면이 없어 저장할 수 없습니다.");
    }

    private ZoneLayout loadValidStoredLayout(Long zoneId, Map<Long, ContextSeat> zoneSeatsById) {
        WookZoneLayoutV2Entity entity = zoneLayoutRepository.findById(zoneId).orElse(null);
        if (entity == null) {
            return null;
        }
        try {
            JsonNode seatsNode = jsonMapper.readTree(entity.getSeatsJson());
            Map<String, Object> envelope = Map.of(
                    "zone_id", entity.getZoneId(),
                    "reference_width", entity.getReferenceWidth(),
                    "reference_height", entity.getReferenceHeight(),
                    "seats", seatsNode);
            return WookPersistenceV2Service.validateLayoutNode(
                    zoneId, zoneSeatsById, jsonMapper.valueToTree(envelope));
        } catch (RuntimeException invalidOrStale) {
            return null;
        }
    }

    private static int compareCanonical(String a, String b) {
        boolean aNum = DIGITS_ONLY.matcher(a).matches();
        boolean bNum = DIGITS_ONLY.matcher(b).matches();
        if (aNum && bNum) {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        }
        return a.compareTo(b);
    }

    private record SeatResolution(SeatEntity seat, String errorReason) {
        static SeatResolution matched(SeatEntity seat) {
            return new SeatResolution(seat, null);
        }

        static SeatResolution error(String reason) {
            return new SeatResolution(null, reason);
        }
    }

    public record AuthorizedAdminBranch(
            Long adminId,
            Long branchId) {
    }

    public record ZoneAnalysisContext(
            Long adminId,
            Long branchId,
            Long floorId,
            Long zoneId,
            String zoneName,
            List<ContextSeat> seats,
            ZoneLayout storedLayout) {
    }

    public record RawAnalysisResult(
            String analysisVehicleId,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            boolean hasInvalidSeatEntry,
            Double videoTimeSec) {
    }

    public record ResolvedAnalysisRow(
            String analysisVehicleId,
            Long seatId,
            String seatNo,
            String parkingStatus,
            String permanentBlockReason,
            boolean initialSaveBlocked,
            String initialSaveBlockReason,
            Double videoTimeSec) {
    }
}
