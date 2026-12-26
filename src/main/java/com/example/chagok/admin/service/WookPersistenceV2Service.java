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
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.Parking_record.service.ParkingStateTransitions;
import com.example.chagok.admin.model.dto.WookV2Dtos.ConfidenceSnapshot;
import com.example.chagok.admin.model.dto.WookV2Dtos.ContextSeat;
import com.example.chagok.admin.model.dto.WookV2Dtos.DbAnalysisRecordItem;
import com.example.chagok.admin.model.dto.WookV2Dtos.LayoutSeat;
import com.example.chagok.admin.model.dto.WookV2Dtos.LinkedParkingRecord;
import com.example.chagok.admin.model.dto.WookV2Dtos.OperationalSaveOutcome;
import com.example.chagok.admin.model.dto.WookV2Dtos.PersistOutcome;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionRecordsResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.ZoneLayout;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookAnalysisResultV2Entity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookAnalysisResultV2Repository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.example.chagok.notification.service.NotificationService;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookPersistenceV2Service {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Pattern DIGITS_ONLY = Pattern.compile("[0-9]+");

    private final AccessChecker accessChecker;
    private final ZoneRepository zoneRepository;
    private final SeatRepository seatRepository;
    private final BranchRepository branchRepository;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final WookAnalysisResultV2Repository analysisResultRepository;
    private final WookZoneLayoutV2Repository zoneLayoutRepository;
    private final JsonMapper jsonMapper;
    private final ObjectProvider<NotificationService> notificationServiceProvider;

    @Transactional(readOnly = true)
    public ZoneContextData loadAuthorizedZoneContext(LoginUser loginUser, Long zoneId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (zoneId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "zoneId가 필요합니다.");
        }
        ZoneEntity zone = zoneRepository.findById(zoneId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "구역을 찾을 수 없습니다."));
        Long branchId = zone.getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);

        List<SeatEntity> seatEntities = seatRepository.findAllByZone_ZoneId(zoneId);
        if (seatEntities.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "해당 구역에 등록된 주차면이 없습니다.");
        }

        List<ContextSeat> seats = new ArrayList<>(seatEntities.size());
        Set<String> seenCanonical = new HashSet<>();
        Set<Long> activeSeatIds = new HashSet<>();
        for (SeatEntity seat : seatEntities) {
            String canonical = canonicalSeatNo(seat.getSeatNo(), zone.getZoneName());
            if (!seenCanonical.add(canonical)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "구역 내 정규화 주차면 번호(" + canonical + ")가 중복되어 분석을 시작할 수 없습니다.");
            }
            seats.add(new ContextSeat(seat.getSeatId(), seat.getSeatNo(), canonical));
            if (seat.isActive() && !seat.isRetired() && zone.isActive() && zone.getFloor().isActive()) {
                activeSeatIds.add(seat.getSeatId());
            }
        }

        seats.sort(Comparator.comparing(ContextSeat::canonicalNo, WookPersistenceV2Service::compareCanonical)
                .thenComparing(ContextSeat::seatId));

        Map<Long, ContextSeat> seatsById = new LinkedHashMap<>();
        for (ContextSeat seat : seats) {
            seatsById.put(seat.seatId(), seat);
        }

        StoredLayoutSnapshot storedSnapshot = loadValidStoredLayoutSnapshot(zoneId, seatsById);
        return new ZoneContextData(
                admin.getAdminId(),
                branchId,
                zoneId,
                zone.getZoneName(),
                List.copyOf(seats),
                Map.copyOf(seatsById),
                Set.copyOf(activeSeatIds),
                storedSnapshot.layout(),
                storedSnapshot.revision());
    }

    @Transactional(readOnly = true)
    public AuthorizedAdmin resolveAuthorizedAdmin(LoginUser loginUser, Long requestedBranchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long adminBranchId = admin.getBranch().getBranchId();
        if (requestedBranchId != null) {
            accessChecker.checkAdminBranch(loginUser, requestedBranchId);
            return new AuthorizedAdmin(admin.getAdminId(), requestedBranchId);
        }
        return new AuthorizedAdmin(admin.getAdminId(), adminBranchId);
    }

    @Transactional(readOnly = true)
    public void verifyAdminSessionOwnership(LoginUser loginUser, Long ownerAdminId, Long branchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        accessChecker.checkAdminBranch(loginUser, branchId);
        if (!admin.getAdminId().equals(ownerAdminId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인이 시작한 분석 세션만 접근할 수 있습니다.");
        }
    }

    @Transactional(readOnly = true)
    public void verifyAdmin(LoginUser loginUser) {
        accessChecker.findAdmin(loginUser);
    }

    /**
     * 사진 배치 교체(WookSeatPhotoReplacementService)와 동일한 parking_zone 행 잠금 및 revision 검증을 적용해
     * 오래된 분석 세션이 최신 구역 배치를 덮어쓰지 못하도록 차단한다.
     */
    @Transactional
    public long saveZoneLayout(Long zoneId, long expectedRevision, ZoneLayout layout) {
        zoneRepository.findByIdForUpdate(zoneId)
                .or(() -> zoneRepository.findById(zoneId))
                .orElseThrow(() -> WookV2ApiException.savePreconditionFailed("구역을 찾을 수 없습니다."));

        WookZoneLayoutV2Entity current = zoneLayoutRepository.findById(zoneId).orElse(null);
        long currentRevision = current == null ? 0L : current.getRevision();
        if (currentRevision != expectedRevision) {
            throw new WookV2ApiException(
                    HttpStatus.CONFLICT,
                    "LAYOUT_REVISION_CONFLICT",
                    "구역 배치가 이미 변경되어 오래된 분석 결과로 덮어쓸 수 없습니다. (expectedRevision="
                            + expectedRevision + ", currentRevision=" + currentRevision + ")");
        }

        long nextRevision = currentRevision + 1L;
        String seatsJson = writeJson(layout.seats());
        WookZoneLayoutV2Entity entity = current != null
                ? current
                : WookZoneLayoutV2Entity.builder()
                        .zoneId(zoneId)
                        .referenceWidth(layout.referenceWidth())
                        .referenceHeight(layout.referenceHeight())
                        .seatsJson(seatsJson)
                        .revision(nextRevision)
                        .build();
        entity.setReferenceWidth(layout.referenceWidth());
        entity.setReferenceHeight(layout.referenceHeight());
        entity.setSeatsJson(seatsJson);
        entity.setRevision(nextRevision);
        zoneLayoutRepository.saveAndFlush(entity);
        return nextRevision;
    }

    /**
     * 정상 번호판 + 확정 주차면 차량의 명시적 수동 저장 트랜잭션.
     * 단일 트랜잭션에서 차량 + 주차기록(PARKED) + 주차면(OCCUPIED/이전 면 해제) + 분석 연결 이력을 함께 영속화한다.
     */
    @Transactional
    public OperationalSaveOutcome saveOperationalVehicleParking(OperationalSaveCommand cmd) {
        String normalizedPlate = normalizePlate(cmd.plate());
        if (normalizedPlate == null) {
            throw WookV2ApiException.savePreconditionFailed("정상 번호판이 없어 운영 주차기록을 저장할 수 없습니다.");
        }
        if (cmd.seatId() == null) {
            throw WookV2ApiException.savePreconditionFailed("단일 주차면(seat_id)이 필요합니다.");
        }

        // DB 수준 멱등성: 동일 (session_id, analysis_vehicle_id, version)이 이미 운영 저장 완료되었으면 재사용한다.
        Optional<WookAnalysisResultV2Entity> existingLog = analysisResultRepository
                .findBySessionIdAndAnalysisVehicleId(cmd.sessionId(), cmd.analysisVehicleId());
        if (existingLog.isPresent()) {
            WookAnalysisResultV2Entity row = existingLog.get();
            if (row.getRecordId() != null
                    && Integer.valueOf(cmd.expectedVersion()).equals(row.getLatestVersion())
                    && ("SAVED".equals(row.getSaveStatus()) || "UPDATED".equals(row.getSaveStatus()))) {
                ParkingRecordEntity existingRecord = parkingRecordRepository.findById(row.getRecordId()).orElse(null);
                SeatEntity existingSeat = existingRecord == null ? null : existingRecord.getSeat();
                if (existingRecord != null && existingSeat != null) {
                    return new OperationalSaveOutcome(
                            row.getAnalysisRecordId(),
                            existingRecord.getRecordId(),
                            existingRecord.getVehicle().getVehicleId(),
                            row.getSaveStatus(),
                            cmd.zoneId(),
                            existingSeat.getSeatId(),
                            existingSeat.getSeatNo(),
                            existingSeat.getOccupancyStatus());
                }
            }
        }

        BranchEntity branch = branchRepository.findById(cmd.branchId())
                .orElseThrow(() -> WookV2ApiException.savePreconditionFailed("지점을 찾을 수 없습니다."));

        // 1) 차량 행 잠금(또는 신규 생성)으로 동일 차량 열린 기록 경합을 직렬화한다.
        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpaceForUpdate(normalizedPlate)
                .orElseGet(() -> vehicleRepository.saveAndFlush(
                        new VehicleEntity(normalizedPlate, null, VehicleType.NORMAL)));

        List<ParkingRecordEntity> openRecords = parkingRecordRepository.findOpenRecords(
                cmd.branchId(), vehicle.getVehicleId());
        ParkingRecordEntity record = openRecords.isEmpty() ? null : openRecords.get(0);
        Long previousSeatId = (record != null && record.getSeat() != null)
                ? record.getSeat().getSeatId() : null;

        // 2) 교착 상태 방지를 위해 이전 주차면과 대상 주차면을 seat_id 오름차순으로 비관적 잠금한다.
        SeatEntity previousSeat = null;
        SeatEntity targetSeat;
        if (previousSeatId != null && !previousSeatId.equals(cmd.seatId())) {
            if (previousSeatId < cmd.seatId()) {
                previousSeat = seatRepository.findByIdForUpdate(previousSeatId).orElse(null);
                targetSeat = requireValidActiveTargetSeatForUpdate(
                        cmd.branchId(), cmd.zoneId(), cmd.seatId(), cmd.expectedSeatNo());
            } else {
                targetSeat = requireValidActiveTargetSeatForUpdate(
                        cmd.branchId(), cmd.zoneId(), cmd.seatId(), cmd.expectedSeatNo());
                previousSeat = seatRepository.findByIdForUpdate(previousSeatId).orElse(null);
            }
        } else {
            targetSeat = requireValidActiveTargetSeatForUpdate(
                    cmd.branchId(), cmd.zoneId(), cmd.seatId(), cmd.expectedSeatNo());
        }

        // 3) 대상 주차면 충돌 검사: 다른 차량 열린 기록 또는 소유 불명확한 OCCUPIED 칸은 덮어쓰지 않는다.
        assertTargetSeatAvailableForVehicle(targetSeat, vehicle.getVehicleId());

        LocalDateTime now = LocalDateTime.now(SEOUL);

        // 4) 기존 열린 기록이 다른 칸을 가리키고 있었다면 다른 유효 기록·차량 연결이 없는 경우에만 이전 칸을 비운다.
        if (previousSeat != null && record != null && record.getStatus() != RecordStatus.EXITING) {
            Long currentRecordId = record.getRecordId();
            boolean hasOtherActiveOnPrevious = parkingRecordRepository.findOpenRecordsBySeat(previousSeat.getSeatId())
                    .stream()
                    .anyMatch(r -> !r.getRecordId().equals(currentRecordId))
                    || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(
                            previousSeat.getSeatId(), vehicle.getVehicleId());
            if (!hasOtherActiveOnPrevious && previousSeat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                previousSeat.updateOccupancy(OccupancyStatus.EMPTY, now);
                seatRepository.saveAndFlush(previousSeat);
            }
        }

        // 5) 열린 기록 재사용 또는 신규 PARKED 기록 생성 (기존 출차·요금·결제 정보 보존)
        boolean createdNew = (record == null);
        if (createdNew) {
            record = ParkingRecordEntity.builder()
                    .branch(branch)
                    .vehicle(vehicle)
                    .seat(targetSeat)
                    .entryTime(now)
                    .status(RecordStatus.PARKED)
                    .build();
        } else {
            record.setSeat(targetSeat);
            record.setStatus(RecordStatus.PARKED);
        }
        ParkingStateTransitions.park(record, targetSeat, now);
        ParkingRecordEntity savedRecord = parkingRecordRepository.saveAndFlush(record);

        // 6) 같은 트랜잭션에서 대상 주차면을 OCCUPIED와 감지 시각으로 반영한다.
        targetSeat.updateOccupancy(OccupancyStatus.OCCUPIED, now);
        seatRepository.saveAndFlush(targetSeat);

        String saveStatus = createdNew ? "SAVED" : "UPDATED";
        String saveReason = "OPERATIONAL_" + saveStatus + "_OCCUPIED";

        // 7) 분석 차량 ID ↔ 운영 주차기록/주차면 연결 이력을 같은 트랜잭션에서 DB에 보존한다.
        WookAnalysisResultV2Entity savedLog = upsertAnalysisRow(
                cmd.sessionId(),
                cmd.adminId(),
                cmd.branchId(),
                cmd.zoneId(),
                cmd.analysisVehicleId(),
                cmd.entryOrder(),
                cmd.initialTrackId(),
                normalizedPlate,
                "OK",
                "MATCHED",
                "PARKED",
                List.of(targetSeat.getSeatId()),
                List.of(targetSeat.getSeatNo()),
                savedRecord.getRecordId(),
                cmd.expectedVersion(),
                saveStatus,
                saveReason,
                null,
                cmd.videoTimeSec());

        signalParkingChanged(cmd.branchId());
        return new OperationalSaveOutcome(
                savedLog.getAnalysisRecordId(),
                savedRecord.getRecordId(),
                vehicle.getVehicleId(),
                saveStatus,
                cmd.zoneId(),
                targetSeat.getSeatId(),
                targetSeat.getSeatNo(),
                targetSeat.getOccupancyStatus());
    }

    /**
     * OCR 실패 차량의 분석 주차 이력 저장 트랜잭션.
     * 가짜 VehicleEntity나 ParkingRecordEntity를 만들지 않고,
     * plate_number=null, ocr_status=OCR_ERROR, record_id=null, save_status=LOG_ONLY로 이력만 보존한다.
     */
    @Transactional
    public OperationalSaveOutcome saveOcrErrorVehicleHistory(OcrErrorSaveCommand cmd) {
        if (cmd.seatId() == null) {
            throw WookV2ApiException.savePreconditionFailed("확정 주차면(seat_id)이 필요합니다.");
        }

        SeatEntity seat = seatRepository.findByIdForUpdate(cmd.seatId())
                .or(() -> seatRepository.findById(cmd.seatId()))
                .orElseThrow(() -> WookV2ApiException.savePreconditionFailed("DB에서 주차면을 찾을 수 없습니다."));
        if (seat.isRetired()
                || !seat.getZone().getZoneId().equals(cmd.zoneId())
                || !seat.getZone().getFloor().getBranch().getBranchId().equals(cmd.branchId())) {
            throw WookV2ApiException.savePreconditionFailed("주차면이 요청 구역/지점에 속하지 않거나 배치 교체로 제외되었습니다.");
        }
        if (cmd.expectedSeatNo() != null && !seat.getSeatNo().equals(cmd.expectedSeatNo())) {
            throw WookV2ApiException.savePreconditionFailed("주차면 ID와 주차면 번호가 일치하지 않습니다.");
        }
        if (!seat.isActive() || !seat.getZone().isActive() || !seat.getZone().getFloor().isActive()) {
            throw WookV2ApiException.savePreconditionFailed("비활성화된 주차면·구역·층에는 저장할 수 없습니다.");
        }

        // DB 수준 멱등성 확인
        Optional<WookAnalysisResultV2Entity> existingLog = analysisResultRepository
                .findBySessionIdAndAnalysisVehicleId(cmd.sessionId(), cmd.analysisVehicleId());
        if (existingLog.isPresent()) {
            WookAnalysisResultV2Entity row = existingLog.get();
            if ("LOG_ONLY".equals(row.getSaveStatus())
                    && Integer.valueOf(cmd.expectedVersion()).equals(row.getLatestVersion())) {
                return new OperationalSaveOutcome(
                        row.getAnalysisRecordId(),
                        null,
                        null,
                        "LOG_ONLY",
                        cmd.zoneId(),
                        seat.getSeatId(),
                        seat.getSeatNo(),
                        seat.getOccupancyStatus());
            }
        }

        WookAnalysisResultV2Entity savedLog = upsertAnalysisRow(
                cmd.sessionId(),
                cmd.adminId(),
                cmd.branchId(),
                cmd.zoneId(),
                cmd.analysisVehicleId(),
                cmd.entryOrder(),
                cmd.initialTrackId(),
                null,
                "OCR_ERROR",
                "OCR_ERROR",
                cmd.parkingStatus(),
                List.of(seat.getSeatId()),
                List.of(seat.getSeatNo()),
                null,
                cmd.expectedVersion(),
                "LOG_ONLY",
                "OCR_ERROR_MANUAL: 번호판 인식 실패로 분석 이력만 수동 저장했습니다.",
                null,
                cmd.videoTimeSec());

        return new OperationalSaveOutcome(
                savedLog.getAnalysisRecordId(),
                null,
                null,
                "LOG_ONLY",
                cmd.zoneId(),
                seat.getSeatId(),
                seat.getSeatNo(),
                seat.getOccupancyStatus());
    }

    @Transactional(readOnly = true)
    public OperationalSaveOutcome verifyExistingOperationalSave(
            String sessionId,
            String analysisVehicleId,
            Long branchId,
            Long zoneId,
            Long recordId,
            Long seatId,
            String previousSaveStatus) {
        SeatEntity seat = seatId == null ? null : seatRepository.findById(seatId).orElse(null);
        if (seat == null || !seat.getZone().getZoneId().equals(zoneId)) {
            return null;
        }
        WookAnalysisResultV2Entity logRow = analysisResultRepository
                .findBySessionIdAndAnalysisVehicleId(sessionId, analysisVehicleId)
                .orElse(null);

        if ("LOG_ONLY".equals(previousSaveStatus)) {
            if (logRow == null) {
                return null;
            }
            return new OperationalSaveOutcome(
                    logRow.getAnalysisRecordId(),
                    null,
                    null,
                    "LOG_ONLY",
                    zoneId,
                    seat.getSeatId(),
                    seat.getSeatNo(),
                    seat.getOccupancyStatus());
        }

        if (recordId == null) {
            return null;
        }
        ParkingRecordEntity record = parkingRecordRepository.findById(recordId)
                .filter(r -> r.getBranch().getBranchId().equals(branchId))
                .orElse(null);
        if (record == null) {
            return null;
        }
        return new OperationalSaveOutcome(
                logRow == null ? null : logRow.getAnalysisRecordId(),
                record.getRecordId(),
                record.getVehicle().getVehicleId(),
                previousSaveStatus == null ? "SAVED" : previousSaveStatus,
                zoneId,
                seat.getSeatId(),
                seat.getSeatNo(),
                seat.getOccupancyStatus());
    }

    /**
     * 명시적 persist=true 호환 경로.
     */
    @Transactional
    public PersistOutcome persistMatchedVehicle(MatchedPersistCommand cmd) {
        String normalizedPlate = normalizePlate(cmd.plate());
        if (normalizedPlate == null) {
            throw new IllegalArgumentException("정상 번호판이 없어 주차기록을 저장할 수 없습니다.");
        }

        BranchEntity branch = branchRepository.findById(cmd.branchId())
                .orElseThrow(() -> new IllegalStateException("지점을 찾을 수 없습니다: " + cmd.branchId()));

        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpaceForUpdate(normalizedPlate)
                .orElseGet(() -> vehicleRepository.saveAndFlush(
                        new VehicleEntity(normalizedPlate, null, VehicleType.NORMAL)));

        ParkingRecordEntity record = null;
        if (cmd.existingRecordId() != null) {
            record = parkingRecordRepository.findById(cmd.existingRecordId())
                    .filter(r -> r.getExitTime() == null
                            && r.getBranch().getBranchId().equals(cmd.branchId())
                            && r.getVehicle().getVehicleId().equals(vehicle.getVehicleId()))
                    .orElse(null);
        }
        if (record == null) {
            List<ParkingRecordEntity> openRecords = parkingRecordRepository.findOpenRecords(
                    cmd.branchId(), vehicle.getVehicleId());
            if (!openRecords.isEmpty()) {
                record = openRecords.get(0);
            }
        }

        LocalDateTime now = LocalDateTime.now(SEOUL);
        boolean createdNew = (record == null);
        if (createdNew) {
            record = ParkingRecordEntity.builder()
                    .branch(branch)
                    .vehicle(vehicle)
                    .seat(null)
                    .entryTime(now)
                    .status(RecordStatus.ENTERED)
                    .build();
        }

        applyParkingStateToRecord(record, createdNew, cmd, vehicle.getVehicleId(), now);
        ParkingRecordEntity savedRecord = parkingRecordRepository.saveAndFlush(record);

        String saveStatus = createdNew ? "SAVED" : "UPDATED";
        String reason = (createdNew ? "PARKING_RECORD_CREATED_" : "PARKING_RECORD_UPDATED_")
                + savedRecord.getStatus().name();

        WookAnalysisResultV2Entity logEntity = upsertAnalysisRow(
                cmd.sessionId(),
                cmd.adminId(),
                cmd.branchId(),
                cmd.zoneId(),
                cmd.analysisVehicleId(),
                cmd.entryOrder(),
                cmd.initialTrackId(),
                normalizedPlate,
                cmd.ocrStatus(),
                cmd.matchStatus(),
                cmd.parkingStatus(),
                cmd.seatIds(),
                cmd.seatNos(),
                savedRecord.getRecordId(),
                cmd.latestVersion(),
                saveStatus,
                reason,
                null,
                cmd.videoTimeSec());

        signalParkingChanged(cmd.branchId());
        return new PersistOutcome(
                logEntity.getAnalysisRecordId(),
                savedRecord.getRecordId(),
                vehicle.getVehicleId(),
                saveStatus,
                reason);
    }

    @Transactional
    public PersistOutcome persistAnalysisLogOnly(LogOnlyPersistCommand cmd) {
        WookAnalysisResultV2Entity logEntity = upsertAnalysisRow(
                cmd.sessionId(),
                cmd.adminId(),
                cmd.branchId(),
                cmd.zoneId(),
                cmd.analysisVehicleId(),
                cmd.entryOrder(),
                cmd.initialTrackId(),
                normalizePlate(cmd.plate()),
                cmd.ocrStatus(),
                cmd.matchStatus(),
                cmd.parkingStatus(),
                cmd.seatIds(),
                cmd.seatNos(),
                cmd.existingRecordId(),
                cmd.latestVersion(),
                cmd.saveStatus(),
                cmd.saveReason(),
                cmd.saveError(),
                cmd.videoTimeSec());

        return new PersistOutcome(
                logEntity.getAnalysisRecordId(),
                logEntity.getRecordId(),
                null,
                cmd.saveStatus(),
                cmd.saveReason());
    }

    /**
     * 실제 DB에 저장된 분석 이력 및 운영 주차기록을 조회한다.
     * 메모리 세션이 소멸한 뒤에도 DB에 저장된 이력은 관리자·지점·구역 권한 검증 후 조회할 수 있다.
     */
    @Transactional(readOnly = true)
    public SessionRecordsResponse getSessionRecordsFromDb(
            LoginUser loginUser,
            String sessionId,
            Long inMemoryOwnerAdminId,
            Long inMemoryBranchId) {
        return getSessionRecordsFromDb(loginUser, sessionId, inMemoryOwnerAdminId, inMemoryBranchId, Map.of());
    }

    @Transactional(readOnly = true)
    public SessionRecordsResponse getSessionRecordsFromDb(
            LoginUser loginUser,
            String sessionId,
            Long inMemoryOwnerAdminId,
            Long inMemoryBranchId,
            Map<String, ConfidenceSnapshot> confidenceByVehicleId) {
        List<WookAnalysisResultV2Entity> rows = analysisResultRepository
                .findAllBySessionIdOrderByEntryOrderAscAnalysisRecordIdAsc(sessionId);

        Long authorizedBranchId;
        if (inMemoryOwnerAdminId != null && inMemoryBranchId != null) {
            verifyAdminSessionOwnership(loginUser, inMemoryOwnerAdminId, inMemoryBranchId);
            authorizedBranchId = inMemoryBranchId;
        } else if (!rows.isEmpty()) {
            WookAnalysisResultV2Entity first = rows.get(0);
            AdminEntity admin = accessChecker.findAdmin(loginUser);
            accessChecker.checkAdminBranch(loginUser, first.getBranchId());
            if (first.getAdminId() != null && !first.getAdminId().equals(admin.getAdminId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인이 저장한 분석 이력만 조회할 수 있습니다.");
            }
            ZoneEntity zone = zoneRepository.findById(first.getZoneId()).orElse(null);
            if (zone != null && !zone.getFloor().getBranch().getBranchId().equals(first.getBranchId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "구역과 지점 권한이 일치하지 않습니다.");
            }
            authorizedBranchId = first.getBranchId();
        } else {
            accessChecker.findAdmin(loginUser);
            throw WookV2ApiException.sessionNotFound();
        }

        Set<Long> recordIds = new LinkedHashSet<>();
        for (WookAnalysisResultV2Entity row : rows) {
            if (row.getRecordId() != null) {
                recordIds.add(row.getRecordId());
            }
        }

        Map<Long, LinkedParkingRecord> linkedById = new HashMap<>();
        if (!recordIds.isEmpty()) {
            for (ParkingRecordEntity record : parkingRecordRepository.findAllById(recordIds)) {
                if (!record.getBranch().getBranchId().equals(authorizedBranchId)) {
                    continue;
                }
                SeatEntity seat = record.getSeat();
                linkedById.put(record.getRecordId(), new LinkedParkingRecord(
                        record.getRecordId(),
                        record.getBranch().getBranchId(),
                        record.getVehicle().getVehicleId(),
                        record.getVehicle().getPlateNumber(),
                        seat == null ? null : seat.getSeatId(),
                        seat == null ? null : seat.getSeatNo(),
                        record.getStatus(),
                        record.getEntryTime(),
                        record.getExitTime(),
                        record.getStatusChangedAt(),
                        record.getFeeAmount(),
                        record.getFeeAmount() == null ? null : record.getPaymentState(),
                        record.getUpdatedAt()));
            }
        }

        int parkingRecordCount = 0;
        int logOnlyCount = 0;
        int failedCount = 0;
        List<DbAnalysisRecordItem> items = new ArrayList<>(rows.size());

        for (WookAnalysisResultV2Entity row : rows) {
            LinkedParkingRecord linked = row.getRecordId() == null ? null : linkedById.get(row.getRecordId());
            if (linked != null) {
                parkingRecordCount++;
            }
            if ("LOG_ONLY".equals(row.getSaveStatus())) {
                logOnlyCount++;
            } else if ("FAILED".equals(row.getSaveStatus())) {
                failedCount++;
            }
            items.add(new DbAnalysisRecordItem(
                    row.getAnalysisRecordId(),
                    row.getSessionId(),
                    row.getBranchId(),
                    row.getZoneId(),
                    row.getAnalysisVehicleId(),
                    row.getEntryOrder(),
                    row.getInitialTrackId(),
                    row.getPlateNumber(),
                    row.getOcrStatus(),
                    row.getMatchStatus(),
                    row.getParkingStatus(),
                    readLongList(row.getSeatIdsJson()),
                    readStringList(row.getSeatNosJson()),
                    row.getLatestVersion(),
                    row.getSaveStatus(),
                    row.getSaveReason(),
                    row.getSaveError(),
                    row.getVideoTimeSec(),
                    row.getRecordId(),
                    linked == null ? null : linked.vehicleId(),
                    row.getCreatedAt(),
                    row.getUpdatedAt(),
                    linked,
                    confidenceByVehicleId == null ? null : confidenceByVehicleId.get(row.getAnalysisVehicleId())));
        }

        return new SessionRecordsResponse(sessionId, items.size(), parkingRecordCount, logOnlyCount, failedCount, items);
    }

    public static String canonicalSeatNo(String seatNo, String zoneName) {
        if (seatNo == null || seatNo.isBlank()) {
            throw new IllegalArgumentException("주차면 번호가 비어 있습니다.");
        }
        String trimmed = seatNo.trim();
        if (DIGITS_ONLY.matcher(trimmed).matches()) {
            return padNumeric(trimmed);
        }
        if (zoneName != null && !zoneName.isBlank()) {
            String lowerSeat = trimmed.toLowerCase(Locale.ROOT);
            String lowerZone = zoneName.trim().toLowerCase(Locale.ROOT);
            if (lowerSeat.startsWith(lowerZone)) {
                String remainder = trimmed.substring(lowerZone.length()).replaceFirst("^[-_\\s]+", "");
                if (!remainder.isEmpty() && DIGITS_ONLY.matcher(remainder).matches()) {
                    return padNumeric(remainder);
                }
            }
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    public static ZoneLayout validateLayoutNode(
            Long expectedZoneId, Map<Long, ContextSeat> zoneSeatsById, JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("layout_ready 데이터가 객체 형식이 아닙니다.");
        }
        JsonNode zoneNode = node.path("zone_id");
        if (!zoneNode.isIntegralNumber() || zoneNode.asLong() != expectedZoneId) {
            throw new IllegalArgumentException("layout_ready의 zone_id가 요청 구역과 일치하지 않습니다.");
        }
        JsonNode widthNode = node.path("reference_width");
        JsonNode heightNode = node.path("reference_height");
        if (!widthNode.isIntegralNumber() || !heightNode.isIntegralNumber()
                || widthNode.asInt() <= 0 || heightNode.asInt() <= 0) {
            throw new IllegalArgumentException("layout_ready의 기준 해상도(reference_width/height)가 올바르지 않습니다.");
        }
        JsonNode seatsNode = node.path("seats");
        if (!seatsNode.isArray() || seatsNode.isEmpty()) {
            throw new IllegalArgumentException("layout_ready의 seats 목록이 비어 있습니다.");
        }

        List<LayoutSeat> validatedSeats = new ArrayList<>();
        Set<Long> seenSeatIds = new HashSet<>();
        for (JsonNode seatNode : seatsNode) {
            if (!seatNode.isObject()) {
                throw new IllegalArgumentException("layout_ready의 seat 항목 형식이 올바르지 않습니다.");
            }
            JsonNode seatIdNode = seatNode.path("seat_id");
            if (!seatIdNode.isIntegralNumber()) {
                throw new IllegalArgumentException("layout_ready의 seat_id가 누락되었거나 올바르지 않습니다.");
            }
            long seatId = seatIdNode.asLong();
            ContextSeat expected = zoneSeatsById.get(seatId);
            if (expected == null) {
                throw new IllegalArgumentException("등록되지 않았거나 다른 구역의 seat_id가 포함되어 있습니다: " + seatId);
            }
            if (!seenSeatIds.add(seatId)) {
                throw new IllegalArgumentException("layout_ready에 중복된 seat_id가 포함되어 있습니다: " + seatId);
            }
            String seatNo = seatNode.path("seat_no").asString("");
            String canonicalNo = seatNode.path("canonical_no").asString("");
            if (!expected.seatNo().equals(seatNo)) {
                throw new IllegalArgumentException(
                        "주차면 번호 불일치(seat_id=" + seatId + ", expected=" + expected.seatNo() + ", actual=" + seatNo + ")");
            }
            if (!expected.canonicalNo().equals(canonicalNo)) {
                throw new IllegalArgumentException(
                        "canonical_no 불일치(seat_id=" + seatId + ", expected=" + expected.canonicalNo() + ", actual=" + canonicalNo + ")");
            }
            List<List<Double>> polygon = validatePolygon(seatId, seatNode.path("polygon"));
            validatedSeats.add(new LayoutSeat(seatId, seatNo, canonicalNo, polygon));
        }

        if (seenSeatIds.size() != zoneSeatsById.size()) {
            throw new IllegalArgumentException(
                    "layout_ready 주차면 개수(" + seenSeatIds.size() + ")가 구역 등록 주차면 개수(" + zoneSeatsById.size() + ")와 일치하지 않습니다.");
        }

        validatedSeats.sort(Comparator.comparing(LayoutSeat::canonicalNo, WookPersistenceV2Service::compareCanonical)
                .thenComparing(LayoutSeat::seatId));
        return new ZoneLayout(expectedZoneId, widthNode.asInt(), heightNode.asInt(), List.copyOf(validatedSeats));
    }

    public static ValidatedSeatSelection validateParkingSeats(
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            Map<Long, ContextSeat> zoneSeatsById,
            Set<Long> activeSeatIds) {
        List<Long> safeIds = seatIds == null ? List.of() : seatIds;
        List<String> safeNos = seatNos == null ? List.of() : seatNos;

        List<Long> resolvedIds = new ArrayList<>(safeIds.size());
        List<String> resolvedNos = new ArrayList<>(safeIds.size());
        Set<Long> seenIds = new HashSet<>();

        for (int i = 0; i < safeIds.size(); i++) {
            Long seatId = safeIds.get(i);
            if (seatId == null) {
                throw new IllegalArgumentException("parking_changed의 seat_ids에 null이 포함되었습니다.");
            }
            if (!seenIds.add(seatId)) {
                throw new IllegalArgumentException("parking_changed의 seat_ids에 중복된 seat_id가 있습니다: " + seatId);
            }
            ContextSeat expected = zoneSeatsById.get(seatId);
            if (expected == null) {
                throw new IllegalArgumentException("구역에 등록되지 않은 seat_id입니다: " + seatId);
            }
            if (!safeNos.isEmpty()) {
                if (safeNos.size() != safeIds.size()) {
                    throw new IllegalArgumentException("seat_ids와 seat_nos의 길이가 일치하지 않습니다.");
                }
                String providedSeatNo = safeNos.get(i);
                if (!expected.seatNo().equals(providedSeatNo)) {
                    throw new IllegalArgumentException(
                            "seat_id(" + seatId + ")와 seat_no(" + providedSeatNo + ")가 DB 주차면(" + expected.seatNo() + ")과 일치하지 않습니다.");
                }
            }
            if ("PARKED".equals(parkingStatus) && activeSeatIds != null && !activeSeatIds.contains(seatId)) {
                throw new IllegalArgumentException("비활성화된 주차면에는 주차 저장을 연결할 수 없습니다: " + expected.seatNo());
            }
            resolvedIds.add(seatId);
            resolvedNos.add(expected.seatNo());
        }

        if ("PARKED".equals(parkingStatus)) {
            if (resolvedIds.size() != 1) {
                throw new IllegalArgumentException(
                        "PARKED 상태는 정확히 1개의 유효한 주차면(seat_id)이 필요합니다. 수신 개수: " + resolvedIds.size());
            }
        } else if (!safeNos.isEmpty() && safeIds.isEmpty()) {
            throw new IllegalArgumentException("seat_id 없이 seat_no만으로 주차면을 임의 연결할 수 없습니다.");
        }

        return new ValidatedSeatSelection(List.copyOf(resolvedIds), List.copyOf(resolvedNos));
    }

    private SeatEntity requireValidActiveTargetSeatForUpdate(
            Long branchId, Long zoneId, Long seatId, String expectedSeatNo) {
        SeatEntity seat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> WookV2ApiException.savePreconditionFailed("DB에서 주차면을 찾을 수 없습니다."));
        if (seat.isRetired()
                || !seat.getZone().getZoneId().equals(zoneId)
                || !seat.getZone().getFloor().getBranch().getBranchId().equals(branchId)) {
            throw WookV2ApiException.savePreconditionFailed("주차면이 요청 구역/지점에 속하지 않거나 배치 교체로 제외되었습니다.");
        }
        if (expectedSeatNo != null && !seat.getSeatNo().equals(expectedSeatNo)) {
            throw WookV2ApiException.savePreconditionFailed("주차면 ID와 주차면 번호가 일치하지 않습니다.");
        }
        if (!seat.isActive() || !seat.getZone().isActive() || !seat.getZone().getFloor().isActive()) {
            throw WookV2ApiException.savePreconditionFailed("비활성화된 주차면·구역·층에는 저장할 수 없습니다.");
        }
        return seat;
    }

    private void assertTargetSeatAvailableForVehicle(SeatEntity targetSeat, Long vehicleId) {
        if (vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(targetSeat.getSeatId(), vehicleId)) {
            throw WookV2ApiException.seatConflict("다른 차량이 연결된 주차면입니다: " + targetSeat.getSeatNo());
        }
        List<ParkingRecordEntity> openOnTarget = parkingRecordRepository.findOpenRecordsBySeat(targetSeat.getSeatId());
        boolean ownedByThisVehicle = false;
        for (ParkingRecordEntity open : openOnTarget) {
            if (!open.getVehicle().getVehicleId().equals(vehicleId)) {
                throw WookV2ApiException.seatConflict(
                        "주차면 " + targetSeat.getSeatNo() + "은(는) 다른 차량이 이미 점유 중입니다.");
            }
            ownedByThisVehicle = true;
        }
        if (targetSeat.getOccupancyStatus() == OccupancyStatus.OCCUPIED && !ownedByThisVehicle) {
            throw WookV2ApiException.seatConflict(
                    "주차면 " + targetSeat.getSeatNo() + "의 점유 소유가 불명확하여 덮어쓸 수 없습니다.");
        }
    }

    private void applyParkingStateToRecord(
            ParkingRecordEntity record,
            boolean createdNew,
            MatchedPersistCommand cmd,
            Long vehicleId,
            LocalDateTime now) {
        if (cmd.parkingStatus() == null) {
            return;
        }
        switch (cmd.parkingStatus()) {
            case "PARKED" -> {
                if (cmd.seatIds() == null || cmd.seatIds().size() != 1) {
                    throw new IllegalArgumentException("PARKED 상태에는 단일 유효 seat_id가 필요합니다.");
                }
                Long targetSeatId = cmd.seatIds().get(0);
                Long previousSeatId = record.getSeat() == null ? null : record.getSeat().getSeatId();

                SeatEntity previousSeat = null;
                SeatEntity targetSeat;
                if (previousSeatId != null && !previousSeatId.equals(targetSeatId)) {
                    if (previousSeatId < targetSeatId) {
                        previousSeat = seatRepository.findByIdForUpdate(previousSeatId).orElse(null);
                        targetSeat = loadAndValidatePersistSeat(targetSeatId, cmd.zoneId());
                    } else {
                        targetSeat = loadAndValidatePersistSeat(targetSeatId, cmd.zoneId());
                        previousSeat = seatRepository.findByIdForUpdate(previousSeatId).orElse(null);
                    }
                } else {
                    targetSeat = loadAndValidatePersistSeat(targetSeatId, cmd.zoneId());
                }

                assertTargetSeatAvailableForVehicle(targetSeat, vehicleId);

                if (previousSeat != null && record.getRecordId() != null && record.getStatus() != RecordStatus.EXITING) {
                    Long currentRecordId = record.getRecordId();
                    boolean otherOpen = parkingRecordRepository.findOpenRecordsBySeat(previousSeat.getSeatId())
                            .stream()
                            .anyMatch(r -> !r.getRecordId().equals(currentRecordId))
                            || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(
                                    previousSeat.getSeatId(), vehicleId);
                    if (!otherOpen && previousSeat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                        previousSeat.updateOccupancy(OccupancyStatus.EMPTY, now);
                        seatRepository.saveAndFlush(previousSeat);
                    }
                }

                record.setSeat(targetSeat);
                record.setStatus(RecordStatus.PARKED);
                ParkingStateTransitions.park(record, targetSeat, now);
                seatRepository.saveAndFlush(targetSeat);
            }
            case "WRONG_PARKING" -> {
                SeatEntity previous = record.getSeat();
                boolean stillInUse = previous != null && (parkingRecordRepository.findOpenRecordsBySeat(previous.getSeatId())
                        .stream().anyMatch(other -> !other.getRecordId().equals(record.getRecordId())
                                && other.getStatus() != RecordStatus.EXITING)
                        || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(previous.getSeatId(), vehicleId));
                if (record.getStatus() != RecordStatus.EXITING) {
                    ParkingStateTransitions.release(record.getVehicle(), previous, now, stillInUse);
                }
                if (cmd.seatIds() != null && cmd.seatIds().size() == 1) {
                    Long seatId = cmd.seatIds().get(0);
                    SeatEntity seat = seatRepository.findById(seatId)
                            .orElseThrow(() -> new IllegalArgumentException("DB에서 주차면을 찾을 수 없습니다: " + seatId));
                    if (seat.isRetired() || !seat.getZone().getZoneId().equals(cmd.zoneId())) {
                        throw new IllegalArgumentException("주차면(" + seatId + ")이 요청 구역(" + cmd.zoneId() + ")에 속하지 않거나 배치 교체로 제외되었습니다.");
                    }
                    record.setSeat(seat);
                } else {
                    record.setSeat(null);
                }
                record.setStatus(RecordStatus.NEEDS_CHECK);
            }
            case "NOT_PARKED" -> {
                if (!createdNew && cmd.hasParkingEvent()) {
                    SeatEntity previous = record.getSeat();
                    boolean stillInUse = previous != null && (parkingRecordRepository.findOpenRecordsBySeat(previous.getSeatId())
                            .stream().anyMatch(other -> !other.getRecordId().equals(record.getRecordId())
                                    && other.getStatus() != RecordStatus.EXITING)
                            || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(previous.getSeatId(), vehicleId));
                    if (record.getStatus() != RecordStatus.EXITING) {
                        ParkingStateTransitions.release(record.getVehicle(), previous, now, stillInUse);
                    }
                    record.setSeat(null);
                    record.setStatus(RecordStatus.ENTERED);
                }
            }
            default -> throw new IllegalArgumentException("알 수 없는 parking_status: " + cmd.parkingStatus());
        }
    }

    private void signalParkingChanged(Long branchId) {
        NotificationService notifications = notificationServiceProvider.getIfAvailable();
        if (notifications != null) notifications.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
    }

    private SeatEntity loadAndValidatePersistSeat(Long seatId, Long zoneId) {
        SeatEntity seat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> new IllegalArgumentException("DB에서 주차면을 찾을 수 없습니다: " + seatId));
        if (seat.isRetired() || !seat.getZone().getZoneId().equals(zoneId)) {
            throw new IllegalArgumentException("주차면(" + seatId + ")이 요청 구역(" + zoneId + ")에 속하지 않거나 배치 교체로 제외되었습니다.");
        }
        if (!seat.isActive() || !seat.getZone().isActive() || !seat.getZone().getFloor().isActive()) {
            throw new IllegalArgumentException("비활성화된 주차면에는 주차할 수 없습니다: " + seat.getSeatNo());
        }
        return seat;
    }

    private WookAnalysisResultV2Entity upsertAnalysisRow(
            String sessionId,
            Long adminId,
            Long branchId,
            Long zoneId,
            String analysisVehicleId,
            int entryOrder,
            String initialTrackId,
            String plateNumber,
            String ocrStatus,
            String matchStatus,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            Long recordId,
            int latestVersion,
            String saveStatus,
            String saveReason,
            String saveError,
            Double videoTimeSec) {
        WookAnalysisResultV2Entity entity = analysisResultRepository
                .findBySessionIdAndAnalysisVehicleId(sessionId, analysisVehicleId)
                .orElseGet(() -> WookAnalysisResultV2Entity.builder()
                        .sessionId(sessionId)
                        .adminId(adminId)
                        .branchId(branchId)
                        .zoneId(zoneId)
                        .analysisVehicleId(analysisVehicleId)
                        .entryOrder(entryOrder)
                        .initialTrackId(initialTrackId)
                        .matchStatus(matchStatus)
                        .latestVersion(latestVersion)
                        .saveStatus(saveStatus)
                        .build());

        if (entity.getAdminId() == null && adminId != null) {
            entity.setAdminId(adminId);
        }
        if (entity.getInitialTrackId() == null && initialTrackId != null) {
            entity.setInitialTrackId(initialTrackId);
        }
        entity.setPlateNumber(plateNumber);
        if (ocrStatus != null) {
            entity.setOcrStatus(ocrStatus);
        }
        entity.setMatchStatus(matchStatus);
        if (parkingStatus != null) {
            entity.setParkingStatus(parkingStatus);
        }
        entity.setSeatIdsJson(writeJson(seatIds == null ? List.of() : seatIds));
        entity.setSeatNosJson(writeJson(seatNos == null ? List.of() : seatNos));
        if (recordId != null) {
            entity.setRecordId(recordId);
        }
        entity.setLatestVersion(Math.max(entity.getLatestVersion() == null ? 0 : entity.getLatestVersion(), latestVersion));
        entity.setSaveStatus(saveStatus);
        entity.setSaveReason(truncate(saveReason, 255));
        entity.setSaveError(truncate(saveError, 500));
        if (videoTimeSec != null) {
            entity.setVideoTimeSec(videoTimeSec);
        }
        return analysisResultRepository.saveAndFlush(entity);
    }

    private StoredLayoutSnapshot loadValidStoredLayoutSnapshot(Long zoneId, Map<Long, ContextSeat> zoneSeatsById) {
        WookZoneLayoutV2Entity entity = zoneLayoutRepository.findById(zoneId).orElse(null);
        if (entity == null) {
            return new StoredLayoutSnapshot(0L, null);
        }
        long revision = entity.getRevision();
        try {
            JsonNode seatsNode = jsonMapper.readTree(entity.getSeatsJson());
            Map<String, Object> envelope = Map.of(
                    "zone_id", entity.getZoneId(),
                    "reference_width", entity.getReferenceWidth(),
                    "reference_height", entity.getReferenceHeight(),
                    "seats", seatsNode);
            return new StoredLayoutSnapshot(revision, validateLayoutNode(zoneId, zoneSeatsById, jsonMapper.valueToTree(envelope)));
        } catch (RuntimeException invalidOrStale) {
            return new StoredLayoutSnapshot(revision, null);
        }
    }

    private record StoredLayoutSnapshot(long revision, ZoneLayout layout) {
    }

    private static List<List<Double>> validatePolygon(long seatId, JsonNode polygonNode) {
        if (!polygonNode.isArray() || polygonNode.size() < 3) {
            throw new IllegalArgumentException("seat_id=" + seatId + "의 polygon은 최소 3개 이상의 꼭짓점이 필요합니다.");
        }
        List<List<Double>> points = new ArrayList<>(polygonNode.size());
        for (JsonNode pt : polygonNode) {
            if (!pt.isArray() || pt.size() != 2 || !pt.get(0).isNumber() || !pt.get(1).isNumber()) {
                throw new IllegalArgumentException("seat_id=" + seatId + "의 polygon 좌표 형식이 올바르지 않습니다.");
            }
            double x = pt.get(0).asDouble();
            double y = pt.get(1).asDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0.0 || x > 1.0 || y < 0.0 || y > 1.0) {
                throw new IllegalArgumentException(
                        "seat_id=" + seatId + "의 polygon 좌표는 [0, 1] 범위의 정규화 좌표여야 합니다.");
            }
            points.add(List.of(x, y));
        }
        return List.copyOf(points);
    }

    private static String padNumeric(String digits) {
        String stripped = digits.replaceFirst("^0+(?!$)", "");
        return stripped.length() == 1 ? "0" + stripped : stripped;
    }

    private static int compareCanonical(String a, String b) {
        boolean aNum = DIGITS_ONLY.matcher(a).matches();
        boolean bNum = DIGITS_ONLY.matcher(b).matches();
        if (aNum && bNum) {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        }
        return a.compareTo(b);
    }

    private static String normalizePlate(String plate) {
        if (plate == null) {
            return null;
        }
        String normalized = plate.replace(" ", "").trim();
        return normalized.isBlank() ? null : normalized;
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private List<Long> readLongList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode arr = jsonMapper.readTree(json);
            if (!arr.isArray()) {
                return List.of();
            }
            List<Long> result = new ArrayList<>(arr.size());
            for (JsonNode n : arr) {
                if (n.isIntegralNumber()) {
                    result.add(n.asLong());
                }
            }
            return List.copyOf(result);
        } catch (JacksonException e) {
            return List.of();
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode arr = jsonMapper.readTree(json);
            if (!arr.isArray()) {
                return List.of();
            }
            List<String> result = new ArrayList<>(arr.size());
            for (JsonNode n : arr) {
                if (n.isString()) {
                    result.add(n.asString());
                }
            }
            return List.copyOf(result);
        } catch (JacksonException e) {
            return List.of();
        }
    }

    public record AuthorizedAdmin(Long adminId, Long branchId) {
    }

    public record ZoneContextData(
            Long adminId,
            Long branchId,
            Long zoneId,
            String zoneName,
            List<ContextSeat> seats,
            Map<Long, ContextSeat> seatsById,
            Set<Long> activeSeatIds,
            ZoneLayout storedLayout,
            long layoutRevision) {

        public ZoneContextData(
                Long adminId,
                Long branchId,
                Long zoneId,
                String zoneName,
                List<ContextSeat> seats,
                Map<Long, ContextSeat> seatsById,
                Set<Long> activeSeatIds,
                ZoneLayout storedLayout) {
            this(adminId, branchId, zoneId, zoneName, seats, seatsById, activeSeatIds, storedLayout, 0L);
        }
    }

    public record ValidatedSeatSelection(List<Long> seatIds, List<String> seatNos) {
    }

    public record OperationalSaveCommand(
            String sessionId,
            Long adminId,
            Long branchId,
            Long zoneId,
            String analysisVehicleId,
            int entryOrder,
            String initialTrackId,
            String plate,
            Long seatId,
            String expectedSeatNo,
            int expectedVersion,
            Double videoTimeSec) {
    }

    public record OcrErrorSaveCommand(
            String sessionId,
            Long adminId,
            Long branchId,
            Long zoneId,
            String analysisVehicleId,
            int entryOrder,
            String initialTrackId,
            String parkingStatus,
            Long seatId,
            String expectedSeatNo,
            int expectedVersion,
            Double videoTimeSec) {
    }

    public record MatchedPersistCommand(
            String sessionId,
            Long adminId,
            Long branchId,
            Long zoneId,
            String analysisVehicleId,
            int entryOrder,
            String initialTrackId,
            String plate,
            String ocrStatus,
            String matchStatus,
            String parkingStatus,
            boolean hasParkingEvent,
            List<Long> seatIds,
            List<String> seatNos,
            Long existingRecordId,
            int latestVersion,
            Double videoTimeSec) {
    }

    public record LogOnlyPersistCommand(
            String sessionId,
            Long adminId,
            Long branchId,
            Long zoneId,
            String analysisVehicleId,
            int entryOrder,
            String initialTrackId,
            String plate,
            String ocrStatus,
            String matchStatus,
            String parkingStatus,
            List<Long> seatIds,
            List<String> seatNos,
            Long existingRecordId,
            int latestVersion,
            String saveStatus,
            String saveReason,
            String saveError,
            Double videoTimeSec) {
    }
}
