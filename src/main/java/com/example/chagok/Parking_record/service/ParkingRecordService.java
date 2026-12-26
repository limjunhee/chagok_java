package com.example.chagok.Parking_record.service;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.example.chagok.payment.service.PaymentService;
import com.example.chagok.register.model.entity.RegisterEntity;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Optional;

import com.example.chagok.Parking_record.model.dto.PlateSaveResult;
import com.example.chagok.Parking_record.service.ParkingRecordVideoService.Direction;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.notification.model.entity.NotificationType;
import com.example.chagok.notification.service.NotificationService;

import tools.jackson.databind.JsonNode;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.Parking_record.model.dto.ViolationRecordDto;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.register.repository.RegisterRepository;

import lombok.RequiredArgsConstructor;

// 주차기록 추가·조회·상태 업데이트 로직
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ParkingRecordService {

    private final ParkingRecordRepository parkingRecordRepository;
    private final BranchRepository branchRepository;
    private final SeatRepository seatRepository;
    private final VehicleRepository vehicleRepository;
    private final AccessChecker accessChecker;
    private final RegisterRepository registerRepository;
    private final NotificationService notificationService;
    private final PaymentService paymentService; // 출차 때 정산 확인

    // 30. 주차기록 추가 (입차)
    @Transactional
    public ParkingRecordDto createRecord(ParkingRecordDto dto) {
        BranchEntity branch = findBranch(dto.getBranchId());
        VehicleEntity vehicle = findVehicle(dto.getVehicleId());
        SeatEntity seat = dto.getSeatId() == null ? null : findSeat(dto.getSeatId()); // 입차 직후엔 주차면 없음

        dto.setRecordId(null); // 새로 만드는 것이므로 id는 DB가 정함
        dto.setExitTime(null); // 입차 시점엔 출차 시간 없음
        if (dto.getEntryTime() == null) dto.setEntryTime(LocalDateTime.now()); // 기본값: 지금
        if (dto.getStatus() == null) {
            // 기본값: 주차면을 알면 PARKED, 모르면 ENTERED(자리 찾는 중)
            dto.setStatus(seat == null ? RecordStatus.ENTERED : RecordStatus.PARKED);
        }
        if (!parkingRecordRepository.findOpenRecords(branch.getBranchId(), vehicle.getVehicleId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 미출차 주차 기록이 있는 차량입니다.");
        }
        ParkingRecordEntity record = dto.dtoToEntity(branch, seat, vehicle);
        if (record.getStatus() == RecordStatus.PARKED) {
            requireAvailableSeat(record, seat);
            ParkingStateTransitions.park(record, seat, LocalDateTime.now(ZoneId.of("Asia/Seoul")));
        }
        ParkingRecordEntity saved = parkingRecordRepository.saveAndFlush(record);
        notificationService.signalBranchAdmins(branch.getBranchId(), NotificationService.PARKING_CHANGED);
        return ParkingRecordDto.entityToDto(saved);
    }

    // 31. 주차기록 조회
    // 관리자일 경우 자기 지점에 대한 기록만 조회
    // 회원일 경우 자기에게 등록된 차량의 기록만 조회
    public ParkingRecordDto getRecord(LoginUser loginUser, Long recordId) {
        ParkingRecordEntity record = findRecord(recordId);
        checkRecordAccess(loginUser, record);
        return ParkingRecordDto.entityToDto(record);
    }

    // 주차기록 목록 조회 (입차 시각 기준 기간, 최근 입차 순)
    // 관리자: 자기 지점 기록 전체 / 회원: 자기에게 등록된 차량의 기록 (get_record와 같은 기준)
    public List<ParkingRecordDto> getRecordAll(LoginUser loginUser, LocalDate from, LocalDate to, RecordStatus status) {
        accessChecker.requireLogin(loginUser);

        // 기간 기본값: 오늘 포함 최근 7일
        LocalDate end = (to == null) ? LocalDate.now() : to;
        LocalDate start = (from == null) ? end.minusDays(6) : from;
        if (start.isAfter(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from은 to보다 늦을 수 없습니다.");
        }
        if (ChronoUnit.DAYS.between(start, end) >= 31) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 기간은 최대 31일입니다.");
        }
        // start 00:00 이상 ~ (end 다음 날) 00:00 미만 → end 날짜 하루 전체 포함
        LocalDateTime startTime = start.atStartOfDay();
        LocalDateTime endTime = end.plusDays(1).atStartOfDay();

        List<ParkingRecordEntity> records;
        if (loginUser.isAdmin()) {
            // 관리자의 현재 지점을 DB에서 조회 (삭제된 관리자면 401)
            Long branchId = accessChecker.findAdmin(loginUser).getBranch().getBranchId();
            records = parkingRecordRepository.findBranchRecords(branchId, startTime, endTime, status);
        } else if (loginUser.isMember()) {
            // TODO: parking_record 에 member_id 가 추가되면 "기록에 저장된 회원 = 나" 로 바꾸기
            List<Long> vehicleIds = registerRepository.findAllByMember_MemberId(loginUser.id()).stream()
                    .map(RegisterEntity::getVehicle)
                    .map(VehicleEntity::getVehicleId)
                    .toList();
            if (vehicleIds.isEmpty()) {
                return List.of(); // 등록한 차량이 없으면 빈 목록
            }
            records = parkingRecordRepository.findVehicleRecords(vehicleIds, startTime, endTime, status);
        } else {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "권한이 없습니다.");
        }
        return records.stream().map(ParkingRecordDto::entityToDto).toList();
    }
    
    // 관리자의 담당 지점에서 현재 NEEDS_CHECK 상태인 기록만 조회합니다.
    public List<ViolationRecordDto> getViolationRecords(LoginUser loginUser) {
        Long branchId = accessChecker.findAdmin(loginUser).getBranch().getBranchId();
        return parkingRecordRepository.findCurrentViolations(branchId, RecordStatus.NEEDS_CHECK)
                .stream().map(ViolationRecordDto::from).toList();
    }

    // 32. 주차기록의 주차 상태 업데이트 (status 필수, seatId·exitTime은 보낸 경우만 반영)
    @Transactional
    public ParkingRecordDto updateStatus(LoginUser loginUser, Long recordId, ParkingRecordDto dto) {
        if (dto.getStatus() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status가 필요합니다.");
        }
        ParkingRecordEntity record = findRecord(recordId);
        accessChecker.checkAdminBranch(loginUser, record.getBranch().getBranchId());

        if (record.getExitTime() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 종료된 주차 기록입니다.");
        }
        vehicleRepository.findByPlateIgnoreSpaceForUpdate(record.getVehicle().getPlateNumber().replace(" ", ""))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "차량을 찾을 수 없습니다."));
        SeatEntity previousSeat = record.getSeat();
        RecordStatus previousStatus = record.getStatus();

        SeatEntity requestedSeat = dto.getSeatId() == null ? previousSeat : findSeat(dto.getSeatId());
        if (dto.getStatus() == RecordStatus.PARKED) requireAvailableSeat(record, requestedSeat);
        record.setStatus(dto.getStatus());
        if (dto.getSeatId() != null) {
            SeatEntity seat = findSeat(dto.getSeatId());
            if (!seat.getZone().getFloor().getBranch().getBranchId().equals(record.getBranch().getBranchId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기록과 주차면의 지점이 일치해야 합니다.");
            }
            record.setSeat(seat);
        }
        if (dto.getStatus() == RecordStatus.EXITED) {
            // 출차: 출차 시간을 안 보내면 지금 시간으로
            record.setExitTime(dto.getExitTime() == null ? LocalDateTime.now() : dto.getExitTime());
        }
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        if (dto.getStatus() == RecordStatus.PARKED) {
            if (previousSeat != null && !previousSeat.getSeatId().equals(record.getSeat().getSeatId())
                    && previousStatus != RecordStatus.EXITING) {
                releaseSeat(record, previousSeat, now);
            }
            SeatEntity vehicleCurrentSeat = record.getVehicle().getSeat();
            if (vehicleCurrentSeat != null && !vehicleCurrentSeat.getSeatId().equals(record.getSeat().getSeatId())) {
                releaseSeat(record, vehicleCurrentSeat, now);
            }
            ParkingStateTransitions.park(record, record.getSeat(), now);
        } else if (dto.getStatus() == RecordStatus.EXITED || dto.getStatus() == RecordStatus.EXITING
                || dto.getStatus() == RecordStatus.ENTERED) {
            if (previousStatus != RecordStatus.EXITING) {
                releaseSeat(record, previousSeat, now);
            }
            SeatEntity vehicleCurrentSeat = record.getVehicle().getSeat();
            if (vehicleCurrentSeat != null) {
                releaseSeat(record, vehicleCurrentSeat, now);
            }
        }
        ParkingRecordEntity saved = parkingRecordRepository.saveAndFlush(record);
        notificationService.signalBranchAdmins(record.getBranch().getBranchId(), NotificationService.PARKING_CHANGED);
        return ParkingRecordDto.entityToDto(saved);
    }

    private void requireAvailableSeat(ParkingRecordEntity record, SeatEntity seat) {
        if (seat == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "주차 처리에는 주차면이 필요합니다.");
        if (!seat.getZone().getFloor().getBranch().getBranchId().equals(record.getBranch().getBranchId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기록과 주차면의 지점이 일치해야 합니다.");
        }
        seatRepository.findByIdForUpdate(seat.getSeatId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주차면을 찾을 수 없습니다."));
        boolean occupiedByOther = parkingRecordRepository.findOpenRecordsBySeat(seat.getSeatId()).stream()
                .anyMatch(other -> !java.util.Objects.equals(other.getRecordId(), record.getRecordId())
                        && other.getStatus() != RecordStatus.EXITING);
        if (occupiedByOther) throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 미출차 기록이 있는 주차면입니다.");
        if (vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(seat.getSeatId(), record.getVehicle().getVehicleId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 차량이 연결된 주차면입니다.");
        }
        boolean sameRecordSeat = record.getRecordId() != null && record.getSeat() != null
                && record.getSeat().getSeatId().equals(seat.getSeatId());
        boolean sameVehicleSeat = record.getVehicle().getSeat() != null
                && record.getVehicle().getSeat().getSeatId().equals(seat.getSeatId());
        if (seat.getOccupancyStatus() == com.example.chagok.parking_seat.model.entity.OccupancyStatus.OCCUPIED
                && !sameRecordSeat && !sameVehicleSeat) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "점유 중인 주차면입니다.");
        }
        if (!seat.isActive() || seat.isRetired() || !seat.getZone().isActive() || !seat.getZone().getFloor().isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "사용할 수 없는 주차면입니다.");
        }
    }

    private void releaseSeat(ParkingRecordEntity record, SeatEntity seat, LocalDateTime now) {
        if (seat == null) return;
        seatRepository.findByIdForUpdate(seat.getSeatId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주차면을 찾을 수 없습니다."));
        boolean stillInUse = seat != null && parkingRecordRepository.findOpenRecordsBySeat(seat.getSeatId()).stream()
                .anyMatch(other -> !java.util.Objects.equals(other.getRecordId(), record.getRecordId())
                        && other.getStatus() != RecordStatus.EXITING);
        stillInUse |= vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(seat.getSeatId(), record.getVehicle().getVehicleId());
        ParkingStateTransitions.release(record.getVehicle(), seat, now, stillInUse);
    }

    // 주차기록을 찾고, 없으면 404
    private ParkingRecordEntity findRecord(Long recordId) {
        if (recordId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "recordId가 필요합니다.");
        }
        return parkingRecordRepository.findById(recordId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주차기록을 찾을 수 없습니다."));
    }

    // 주차기록 조회 권한 확인
    private void checkRecordAccess(LoginUser loginUser, ParkingRecordEntity record) {
        accessChecker.requireLogin(loginUser);

        // 관리자: 기록의 지점 = 내 지점 (삭제된 관리자면 401, 다른 지점이면 403)
        if (loginUser.isAdmin()) {
            accessChecker.checkAdminBranch(loginUser, record.getBranch().getBranchId());
            return;
        }

        // 회원: 기록의 차량이 나에게 등록된 차량인지
        // TODO: parking_record 에 member_id 가 추가되면 "기록에 저장된 회원 = 나" 로 바꾸기
        Long vehicleId = record.getVehicle().getVehicleId();
        if (!loginUser.isMember()
                || !registerRepository.existsByMember_MemberIdAndVehicle_VehicleId(loginUser.id(), vehicleId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인 차량의 주차기록만 조회할 수 있습니다.");
        }
    }

    private BranchEntity findBranch(Long branchId) {
        if (branchId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "branchId가 필요합니다.");
        }
        return branchRepository.findById(branchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "지점을 찾을 수 없습니다."));
    }

    private VehicleEntity findVehicle(Long vehicleId) {
        if (vehicleId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "vehicleId가 필요합니다.");
        }
        return vehicleRepository.findByIdForUpdate(vehicleId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "차량을 찾을 수 없습니다."));
    }

    private SeatEntity findSeat(Long seatId) {
        return seatRepository.findById(seatId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주차면을 찾을 수 없습니다."));
    }

        // 번호판 인식 결과를 주차 기록으로 저장합니다. (입차: 새 기록 / 출차: 열린 기록에 출차 시각)
    @Transactional
    public List<PlateSaveResult> saveRecognition(LoginUser loginUser, Direction direction, JsonNode recognition) {
        BranchEntity branch = accessChecker.findAdmin(loginUser).getBranch(); // 관리자 지점에 저장
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        List<PlateSaveResult> results = new ArrayList<>();

        for (JsonNode car : recognition.path("차량목록")) {
            int order = car.path("순서").asInt();
            JsonNode plateNode = car.path("번호판");
            String plate = (plateNode.isNull() || plateNode.isMissingNode()) ? null : plateNode.asString().replace(" ", "");
            boolean ok = "OK".equals(car.path("상태").asString());

            if (plate == null || plate.isBlank()) {
                results.add(new PlateSaveResult(order, null, "번호판 판독 불가", null));
            } else if (direction == Direction.IN) {
                results.add(enter(branch, plate, ok, now, order));
            } else {
                results.add(exit(branch, plate, now, order));
            }
        }

        // 입차·출차가 하나라도 저장됐으면 지점 관리자 화면에 갱신 신호 (대시보드 숫자 등)
        // 차마다 X, 영상 하나당 한 번 -> 영상 하나에 차 5대일 때 신호 5번 가는 걸 방지
        if (results.stream().anyMatch(r -> r.recordId() != null)) {
            notificationService.signalBranchAdmins(branch.getBranchId(), NotificationService.PARKING_CHANGED);
        }

        return results;
    }

    // 입차: 처음 보는 번호판은 비회원 차량으로 등록, 이미 주차 중이면 중복 저장 안 함
    private PlateSaveResult enter(BranchEntity branch, String plate, boolean ok, LocalDateTime now, int order) {
        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpace(plate)
                .orElseGet(() -> vehicleRepository.save(new VehicleEntity(plate, null, VehicleType.NORMAL)));

        if (!parkingRecordRepository.findOpenRecords(branch.getBranchId(), vehicle.getVehicleId()).isEmpty()) {
            return new PlateSaveResult(order, plate, "이미 주차 중", null);
        }
        ParkingRecordEntity record = parkingRecordRepository.save(ParkingRecordEntity.builder()
                .branch(branch)
                .vehicle(vehicle)
                .entryTime(now)
                .status(ok ? RecordStatus.ENTERED : RecordStatus.NEEDS_CHECK)
                .build());
        notifyEntry(branch, plate, ok, record.getRecordId()); // 메서드 notifyEntry() -> 확인이 필요하다면 관리자에게 알린다.
        return new PlateSaveResult(order, plate, ok ? "입차 기록 생성" : "입차 기록 생성 (확인 필요)", record.getRecordId());
    }

    // 입차 알림: 번호판 확인 필요 → NEEDS_CHECK
    // TODO: '미등록 차량' 관련 알림은 등록 기준이 회의에서 정해지면 추가하자. 미등록 기준이 정해지면 else if만 추가하면 되게 하기 위해 메서드로 뺐음.
    private void notifyEntry(BranchEntity branch, String plate, boolean ok, Long recordId) {
        // 인식 상태가 OK가 아니라면? == NEEDS_CHECK로 저장되었다면?
        if (!ok) {
            notificationService.notifyBranchAdmins(branch.getBranchId(), NotificationType.NEEDS_CHECK,
            plate + " 차량 번호판 확인이 필요합니다.", recordId);
        }

        // 정상 인식 시 -> 알림 없다
        // 이미 주차중이면 -> enter가 먼저 return해서 알림 없다
    }

    // 출차: 아직 출차 안 한 기록에 출차 시각과 EXITED 상태
    private PlateSaveResult exit(BranchEntity branch, String plate, LocalDateTime now, int order) {
        Optional<VehicleEntity> vehicle = vehicleRepository.findByPlateIgnoreSpaceForUpdate(plate);
        if (vehicle.isEmpty()) {
            return new PlateSaveResult(order, plate, "입차 기록 없음", null);
        }
        List<ParkingRecordEntity> open = parkingRecordRepository.findOpenRecords(branch.getBranchId(), vehicle.get().getVehicleId());
        if (open.isEmpty()) {
            return new PlateSaveResult(order, plate, "입차 기록 없음", null);
        }
        ParkingRecordEntity record = open.get(0);
        RecordStatus previousStatus = record.getStatus();
        String settle = paymentService.settleOnExit(record, now); // 정산 확인 (출차 시각 기준)
        record.setExitTime(now);
        record.setStatus(RecordStatus.EXITED);
        // EXITING 상태는 이미 주차면 이탈 시 점유 해제되었으므로 과거 위치 이력(record.seat)의 점유를 덮어쓰지 않는다.
        if (previousStatus != RecordStatus.EXITING) {
            releaseSeat(record, record.getSeat(), now);
        }
        SeatEntity vehicleCurrentSeat = record.getVehicle().getSeat();
        if (vehicleCurrentSeat != null) {
            releaseSeat(record, vehicleCurrentSeat, now);
        }
        return new PlateSaveResult(order, plate, settle, record.getRecordId());
    }

}
