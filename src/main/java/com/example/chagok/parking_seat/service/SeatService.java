package com.example.chagok.parking_seat.service;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.dto.RecognizedSeatSaveResult;
import com.example.chagok.parking_seat.model.dto.SeatDto;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

// 주차면 등록·수정과 빈자리 집계 로직을 처리합니다.
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SeatService {

    // 구역 접두사를 뺀 번호가 숫자일 때만 앞자리 0을 제거해 중복을 비교합니다.
    private static final Pattern NUMERIC_SEAT_NO = Pattern.compile("[0-9]+");

    private final SeatRepository seatRepository;
    private final FloorRepository floorRepository;
    private final ZoneRepository zoneRepository;
    private final EntityManager entityManager;
    private final AccessChecker accessChecker;

    // 구역과 번호 중복을 확인한 뒤 주차면을 저장합니다.
    @Transactional
    public SeatDto createSeat(LoginUser loginUser, Long zoneId, String seatNo, SeatType seatType) {
        ZoneEntity zone = findZone(zoneId);
        accessChecker.checkAdminBranch(loginUser, zone.getFloor().getBranch().getBranchId());
        String number = validateSeatNo(seatNo);
        if (seatRepository.existsByZone_ZoneIdAndSeatNo(zoneId, number)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 구역에 같은 주차면 번호가 있습니다.");
        }
        SeatType type = seatType == null ? SeatType.NORMAL : seatType;
        return saveSeat(new SeatEntity(zone, number, type));
    }

    // 구역의 주차면 목록을 조회해 DTO로 변환합니다.
    public List<SeatDto> getSeats(Long zoneId) {
        findZone(zoneId);
        return seatRepository.findAllByZone_ZoneId(zoneId).stream()
                .map(SeatDto::from)
                .toList();
    }

    /**
     * 필요한 층과 구역을 찾거나 생성하고, 해당 구역에 빠진 주차면을 추가합니다.
     * 세 단계를 한 트랜잭션으로 처리하므로 저장 중 오류가 나면 이번 변경을 모두 되돌립니다.
     */
    @Transactional
    public RecognizedSeatSaveResult saveRecognizedSeats(
            LoginUser loginUser, Long branchId, String floorName, Integer floorOrder, String zoneName,
            List<String> seatNos) {
        accessChecker.checkAdminBranch(loginUser, branchId);
        // 잘못된 입력은 지점에 잠금을 걸기 전에 검사합니다.
        String floorLabel = validateLocationName(floorName, "층 이름");
        String zoneLabel = validateLocationName(zoneName, "구역명");
        if (floorOrder == null || seatNos == null || seatNos.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "층 순서와 주차면 번호 목록이 필요합니다.");
        }
        List<String> numbers = seatNos.stream().map(this::validateSeatNo).toList();

        // 층과 구역이 처음 등록되는 경우에도 잠글 수 있도록 이미 존재하는 지점 행을 사용합니다.
        // 같은 지점의 일괄 등록 요청은 앞선 트랜잭션이 끝난 뒤 기존 데이터를 확인합니다.
        BranchEntity branch = findBranch(branchId, LockModeType.PESSIMISTIC_WRITE);
        try {
            // 기존 층과 구역을 재사용하고, 최초 등록일 때 활성 상태의 일반층과 구역을 생성합니다.
            FloorEntity floor = floorRepository.findByBranch_BranchIdAndFloorName(branchId, floorLabel)
                    .orElseGet(() -> floorRepository.save(FloorEntity.builder()
                            .branch(branch)
                            .floorName(floorLabel)
                            .floorOrder(floorOrder)
                            .floorType(FloorType.NORMAL)
                            .active(true)
                            .build()));
            ZoneEntity zone = zoneRepository.findByFloor_FloorIdAndZoneName(floor.getFloorId(), zoneLabel)
                    .orElseGet(() -> zoneRepository.save(new ZoneEntity(floor, zoneLabel, null)));

            // 이미 등록된 면의 번호를 비교 키로 모아 기존 유형과 사용 상태를 보존합니다.
            List<SeatEntity> storedSeats = seatRepository.findAllByZone_ZoneId(zone.getZoneId());
            Set<String> storedKeys = new HashSet<>();
            for (SeatEntity seat : storedSeats) {
                storedKeys.add(seatRegistrationKey(seat.getSeatNo(), zone.getZoneName()));
            }

            // Set에 새로 들어간 번호만 저장 대상으로 삼아 같은 요청 안의 중복도 걸러냅니다.
            List<SeatEntity> newSeats = new ArrayList<>();
            for (String number : numbers) {
                if (storedKeys.add(seatRegistrationKey(number, zone.getZoneName()))) {
                    newSeats.add(new SeatEntity(zone, number, SeatType.NORMAL));
                }
            }

            // 새 주차면을 DB에 반영해 제약 조건을 확인하고, 기존 면을 포함한 구역 전체 목록을 반환합니다.
            List<SeatDto> seats = new ArrayList<>(storedSeats.size() + newSeats.size());
            storedSeats.stream().map(SeatDto::from).forEach(seats::add);
            seatRepository.saveAllAndFlush(newSeats).stream().map(SeatDto::from).forEach(seats::add);
            return new RecognizedSeatSaveResult(FloorDto.entityToDto(floor), ZoneDto.from(zone), seats,
                    newSeats.size());
        } catch (DataIntegrityViolationException exception) {
            // DB 제약 조건이 충돌하면 409를 반환해 화면에서 다시 조회하거나 저장할 수 있게 합니다.
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "층·구역·주차면 정보가 변경되었습니다. 다시 저장해 주세요.", exception);
        }
    }

    // 지점의 층과 구역을 순서대로 찾고, 아직 등록 전인 층이나 구역에는 빈 목록을 반환합니다.
    public List<SeatDto> getStoredZoneSeats(Long branchId, String floorName, String zoneName) {
        String floorLabel = validateLocationName(floorName, "층 이름");
        String zoneLabel = validateLocationName(zoneName, "구역명");
        findBranch(branchId, LockModeType.NONE);
        return floorRepository.findByBranch_BranchIdAndFloorName(branchId, floorLabel)
                .flatMap(floor -> zoneRepository.findByFloor_FloorIdAndZoneName(floor.getFloorId(), zoneLabel))
                .map(zone -> getSeats(zone.getZoneId()))
                .orElseGet(List::of);
    }

    // 요청에 포함된 번호와 유형을 검증해 수정합니다.
    @Transactional
    public SeatDto updateSeat(LoginUser loginUser, Long seatId, String seatNo, SeatType seatType) {
        if (seatNo == null && seatType == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "수정할 주차면 번호 또는 유형이 필요합니다.");
        }
        SeatEntity seat = findSeat(seatId);
        accessChecker.checkAdminBranch(loginUser, seat.getZone().getFloor().getBranch().getBranchId());
        String number = seatNo == null ? seat.getSeatNo() : validateSeatNo(seatNo);
        if (!number.equals(seat.getSeatNo())
                && seatRepository.existsByZone_ZoneIdAndSeatNo(seat.getZone().getZoneId(), number)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 구역에 같은 주차면 번호가 있습니다.");
        }
        SeatType type = seatType == null ? seat.getSeatType() : seatType;
        seat.changeDetails(number, type);
        return saveSeat(seat);
    }

    // 전달받은 사용 여부를 주차면에 반영합니다.
    @Transactional
    public SeatDto changeActive(LoginUser loginUser, Long seatId, Boolean active) {
        if (active == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "active 값이 필요합니다.");
        }
        SeatEntity seat = findSeat(seatId);
        accessChecker.checkAdminBranch(loginUser, seat.getZone().getFloor().getBranch().getBranchId());
        seat.changeActive(active);
        return saveSeat(seat);
    }

    // 운영 중인 지점의 활성 층·구역·주차면 중 EMPTY인 자리만 셉니다.
    public long getRemainingSeats(Long branchId) {
        if (entityManager.find(BranchEntity.class, branchId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "지점을 찾을 수 없습니다.");
        }
        return entityManager.createQuery("""
                select count(s) from SeatEntity s
                where s.zone.floor.branch.branchId = :branchId
                  and s.zone.floor.branch.status = :branchStatus
                  and s.zone.floor.active = true
                  and s.zone.active = true
                  and s.active = true
                  and s.retiredAt is null
                  and s.occupancyStatus = :occupancyStatus
                """, Long.class)
                .setParameter("branchId", branchId)
                .setParameter("branchStatus", BranchStatus.OPERATING)
                .setParameter("occupancyStatus", OccupancyStatus.EMPTY)
                .getSingleResult();
    }

    // 주차면을 조회하고, 없으면 404 오류를 반환합니다.
    private SeatEntity findSeat(Long seatId) {
        return seatRepository.findById(seatId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주차면을 찾을 수 없습니다."));
    }

    // 구역 ID의 입력 여부와 구역 존재 여부를 확인합니다.
    private ZoneEntity findZone(Long zoneId) {
        if (zoneId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "zoneId가 필요합니다.");
        }
        return zoneRepository.findById(zoneId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "구역을 찾을 수 없습니다."));
    }

    // 쓰기 요청은 같은 지점의 일괄 등록을 조율할 때 잠금을 걸고, 목록 조회는 잠금 없이 지점만 확인합니다.
    private BranchEntity findBranch(Long branchId, LockModeType lockMode) {
        if (branchId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "branchId가 필요합니다.");
        }
        BranchEntity branch = entityManager.find(BranchEntity.class, branchId, lockMode);
        if (branch == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "지점을 찾을 수 없습니다.");
        }
        return branch;
    }

    // 층·구역 이름의 필수 여부와 길이를 검사하고, 조회와 저장에 같은 공백 처리 기준을 적용합니다.
    private String validateLocationName(String name, String label) {
        if (name == null || name.isBlank() || name.trim().length() > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "은(는) 1~10자여야 합니다.");
        }
        return name.trim();
    }

    // 같은 C 구역의 C01, C-01, 01을 비교 키 1로 통일해 재등록 시 중복을 막습니다.
    // 숫자 형식으로 해석되는 번호에만 이 규칙을 적용하고 DB에는 검증한 번호 표기를 저장합니다.
    private String seatRegistrationKey(String seatNo, String zoneName) {
        String number = seatNo.trim().toLowerCase(Locale.ROOT);
        if (NUMERIC_SEAT_NO.matcher(number).matches()) {
            return number.replaceFirst("^0+(?!$)", "");
        }

        String zonePrefix = zoneName.toLowerCase(Locale.ROOT);
        if (number.startsWith(zonePrefix)) {
            String bay = number.substring(zonePrefix.length()).replaceFirst("^-", "");
            if (NUMERIC_SEAT_NO.matcher(bay).matches()) {
                return bay.replaceFirst("^0+(?!$)", "");
            }
        }
        return number;
    }

    // 주차면 번호의 필수값과 길이를 검사하고 양끝 공백을 제거합니다.
    private String validateSeatNo(String seatNo) {
        if (seatNo == null || seatNo.isBlank() || seatNo.trim().length() > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "주차면 번호는 1~10자여야 합니다.");
        }
        return seatNo.trim();
    }

    // 주차면을 DB에 저장하고 제약 조건 위반을 409 오류로 처리합니다.
    private SeatDto saveSeat(SeatEntity seat) {
        try {
            return SeatDto.from(seatRepository.saveAndFlush(seat));
        } catch (DataIntegrityViolationException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "주차면 번호 중복 또는 연결된 구역을 확인해 주세요.", exception);
        }
    }
}
