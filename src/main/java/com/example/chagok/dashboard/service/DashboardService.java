package com.example.chagok.dashboard.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.dashboard.model.dto.DashboardDto;
import com.example.chagok.dashboard.model.dto.DashboardDto.FloorSeat;
import com.example.chagok.dashboard.model.dto.DashboardDto.SeatCount;
import com.example.chagok.dashboard.model.dto.SpecialSeatDto;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;

// 관리자 대시보드 현황 집계 (조회만 하므로 다른 도메인 리포지토리는 고치지 않고 JPQL로 직접 집계)
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {

    private final AccessChecker accessChecker;
    private final FloorRepository floorRepository;
    private final EntityManager entityManager;

    // 관리자가 자신이 속한 지점의 현황에 대한 대시보드(보고서) 하나를 채워서 돌려주는 메소드
    // 1. 지점번호(branchId)와 기간
    // 2. 전체 주차면 상태(전체 개수, 점유된 개수, 비어있는 개수) / 층별 주차면 상태(B1, B2, B3...)
    // 3. 현 지점 에서 상태(status)에 따른 차량 개수(입차, 출차, 주차 중, 확인 필요)
    public DashboardDto getDashboard(LoginUser loginUser, String period) {
        
        // 요청한 사람의 지점이 어디인지 탐색
        AdminEntity admin = accessChecker.findAdmin(loginUser); // 이 메소드를 요청한 관리자를 확인 (회원이면 403, 삭제된 관리자면 401)
        BranchEntity branch = admin.getBranch();                // 확인된 관리자의 지점
        Long branchId = branch.getBranchId();                   // 지점 번호

        // [1] 집계 기간 설정
        // 기간: 오늘 / 최근 7일 / 최근 30일 (오늘 포함, 내일 00:00 미만까지)
        String p = (period == null || period.isBlank()) ? "today" : period; // period를 안보냈으면 오늘로
        LocalDate today = LocalDate.now();
        
        // period에 따라 기간 시작 날짜를 선정(오늘로부터 [case] 전까지)
        LocalDate startDate = switch (p) {
            case "today" -> today;                              // 오늘부터
            case "7d" -> today.minusDays(6);    // 6일 전부터 
            case "30d" -> today.minusDays(29);  // 29일 전부터
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "period는 today, 7d, 30d 중 하나여야 합니다.");
        };

        LocalDateTime from = startDate.atStartOfDay();                  // 시작 날짜의 00:00
        LocalDateTime to = today.plusDays(1).atStartOfDay(); // 내일 00:00
        // -> 11월 11일 00:00부터 12월 11일 00:00 까지(30d 기준)

        // [2] 주차면 칸 채우기
        // 1. 층별 주차면 점유 상태 집계를 집계하도록 DB에게 질문 던지기 (사용 중인 층·구역·면만)
        // entityManager.createQuery(): JPQL 쿼리를 직접 써서 실행
        // JPQL : 데이터베이스 테이블이 아니라 JPA 엔티티 객체를 대상으로 조회·조작하는 객체지향 쿼리 언어
        List<Object[]> rows = entityManager.createQuery("""
                select s.zone.floor.floorId, s.occupancyStatus, count(s)
                from SeatEntity s
                where s.zone.floor.branch.branchId = :branchId
                  and s.zone.floor.active = true
                  and s.zone.active = true
                  and s.active = true
                  and s.retiredAt is null
                group by s.zone.floor.floorId, s.occupancyStatus
                """, Object[].class)
                .setParameter("branchId", branchId)
                .getResultList(); // -> "branchId번 지점 주차면을 층별로, 상태별로 몇 개인지 세라"고 DB에게 전달
                                  // -> DB가 표 형태로 응답함

        // 2. 층별로 묶어 주차면 현황 나타내기
        // floorId → (상태 → 개수)
        Map<Long, Map<OccupancyStatus, Long>> countByFloor = new HashMap<>();
        for (Object[] row : rows) {
            countByFloor.computeIfAbsent((Long) row[0], id -> new EnumMap<>(OccupancyStatus.class))
                    .put((OccupancyStatus) row[1], (Long) row[2]);
        }
        // ===== [층별 정리 예시] =====
        // countByFloor = {
        //   3 → { OCCUPIED: 1, EMPTY: 5 },
        //   2 → { OCCUPIED: 1, EMPTY: 4, UNKNOWN: 1 },
        //   1 → { OCCUPIED: 1, EMPTY: 4 }
        // }

        // 3. 층 목록을 돌면서 층별 칸 채우기
        // 사용 중인 층을 층 순서대로 (주차면이 없는 층도 0으로 표시)
        List<FloorSeat> floors = floorRepository.findAllByBranch_BranchIdOrderByFloorOrderAsc(branchId).stream()
                .filter(FloorEntity::isActive)
                .map(floor -> toFloorSeat(floor, countByFloor.getOrDefault(floor.getFloorId(), Map.of())))
                .toList();

        // 4. 층별 숫자를 더해서 전체 칸 채우기
        SeatCount seat = new SeatCount(
                floors.stream().mapToLong(FloorSeat::total).sum(),
                floors.stream().mapToLong(FloorSeat::occupied).sum(),
                floors.stream().mapToLong(FloorSeat::empty).sum(),
                floors.stream().mapToLong(FloorSeat::unknown).sum());

        // [3]. 주차 기록 숫자 칸 채우기 -> 입차·출차 수 (기간 내), 현재 주차 중·확인 필요 수 (지금 기준)
        long entries = countRecords("r.entryTime >= :from and r.entryTime < :to", branchId, from, to, null);
        long exits = countRecords("r.exitTime >= :from and r.exitTime < :to", branchId, from, to, null);
        long parkedNow = countRecords("r.status <> :status", branchId, null, null, RecordStatus.EXITED);
        long needsCheck = countRecords("r.status = :status", branchId, null, null, RecordStatus.NEEDS_CHECK);

        // [4] 대시보드 돌려주기(컨트롤러가 이 대시보드를 JSON으로 바꿔서 화면에 보냄)
        return new DashboardDto(branchId, branch.getName(), p, from, to,
                seat, floors, entries, exits, parkedNow, needsCheck);
    }

    // 현 지점의 전용 주차면 목록 (VIP·장애인·전기자동차)
    // 대상: 주차면 종류가 일반이 아니거나, VIP 전용층에 있는 면 (사용 중인 층·구역만, 사용 중지된 면은 포함)
    public SpecialSeatDto getSpecialSeats(LoginUser loginUser){
        BranchEntity branch = accessChecker.findAdmin(loginUser).getBranch(); //회원이면 403

        // join fetch로 구역/층 정보를 한 번에 가져옴 (주차면마다 구역, 층 조회가 따로 나가는 것을 방지함)
        List<SeatEntity> seats = entityManager.createQuery("""
                select s from SeatEntity s
                join fetch s.zone z
                join fetch z.floor f
                where f.branch.branchId = :branchId
                  and f.active = true
                  and z.active = true
                  and s.retiredAt is null
                  and (s.seatType <> :normal or f.floorType = :vipOnly)
                order by f.floorOrder desc, z.zoneName, s.seatNo
                """, SeatEntity.class)
                .setParameter("branchId", branch.getBranchId())
                .setParameter("normal", SeatType.NORMAL)
                .setParameter("vipOnly", FloorType.VIP_ONLY)
                .getResultList();

        return new SpecialSeatDto(branch.getBranchId(), branch.getName(), seats.stream().map(SpecialSeatDto.Seat::from).toList());
    }

    // 층별 칸 한 줄을 만듬
    private FloorSeat toFloorSeat(FloorEntity floor, Map<OccupancyStatus, Long> count) {
        long occupied = count.getOrDefault(OccupancyStatus.OCCUPIED, 0L);
        long empty = count.getOrDefault(OccupancyStatus.EMPTY, 0L);
        long unknown = count.getOrDefault(OccupancyStatus.UNKNOWN, 0L);
        return new FloorSeat(floor.getFloorId(), floor.getFloorName(),
                occupied + empty + unknown, occupied, empty, unknown);
    }

    // 지점의 주차기록 개수 (condition에 쓰인 파라미터만 넣음)
    private long countRecords(String condition, Long branchId,
            LocalDateTime from, LocalDateTime to, RecordStatus status) {
        var query = entityManager.createQuery(
                "select count(r) from ParkingRecordEntity r where r.branch.branchId = :branchId and " + condition,
                Long.class)
                .setParameter("branchId", branchId);
        if (from != null)
            query.setParameter("from", from).setParameter("to", to);
        if (status != null)
            query.setParameter("status", status);
        return query.getSingleResult();
    }
}