package com.example.chagok.Parking_record.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;

// JpaRepository<엔티티, PK 타입>
public interface ParkingRecordRepository extends JpaRepository<ParkingRecordEntity, Long> {

    // 날짜와 관계없이 현재 확인이 필요한 기록만 조회합니다. 주차면 없는 기록도 포함합니다.
    @Query("""
            select r from ParkingRecordEntity r
            join fetch r.branch
            join fetch r.vehicle
            left join fetch r.seat s
            left join fetch s.zone z
            left join fetch z.floor
            where r.branch.branchId = :branchId and r.status = :status
            order by coalesce(r.statusChangedAt, r.updatedAt, r.entryTime) desc, r.recordId desc
            """)
    List<ParkingRecordEntity> findCurrentViolations(@Param("branchId") Long branchId,
            @Param("status") RecordStatus status);

    // 관리자용: 한 지점의 기간 내 입차 기록 (status가 null이면 전체), 최근 입차 순
    // join fetch: 번호판을 같이 쓰므로 차량을 한 번에 가져옴 (기록마다 차량 조회가 따로 나가는 것 방지)
    @Query("""
            select r from ParkingRecordEntity r
            join fetch r.vehicle
            where r.branch.branchId = :branchId
              and r.entryTime >= :start and r.entryTime < :end
              and (:status is null or r.status = :status)
            order by r.entryTime desc
            """)
    List<ParkingRecordEntity> findBranchRecords(@Param("branchId") Long branchId,
            @Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
            @Param("status") RecordStatus status);

    // 회원용: 여러 차량의 기간 내 입차 기록 (status가 null이면 전체), 최근 입차 순
    @Query("""
            select r from ParkingRecordEntity r
            join fetch r.vehicle
            where r.vehicle.vehicleId in :vehicleIds
              and r.entryTime >= :start and r.entryTime < :end
              and (:status is null or r.status = :status)
            order by r.entryTime desc
            """)
    List<ParkingRecordEntity> findVehicleRecords(@Param("vehicleIds") List<Long> vehicleIds,
            @Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
            @Param("status") RecordStatus status);

    // 아직 출차하지 않은 기록 (같은 지점 + 같은 차량, 최근 입차 순)
    @Query("""
            select r from ParkingRecordEntity r
            where r.branch.branchId = :branchId
              and r.vehicle.vehicleId = :vehicleId
              and r.exitTime is null
            order by r.entryTime desc
            """)
    List<ParkingRecordEntity> findOpenRecords(@Param("branchId") Long branchId,
            @Param("vehicleId") Long vehicleId);

    // 특정 주차면에 현재 물리적으로 점유 연결되어 있고 아직 출차하지 않은 기록 (EXITING은 과거 위치 이력이므로 제외)
    @Query("""
            select r from ParkingRecordEntity r
            join fetch r.vehicle
            where r.seat.seatId = :seatId
              and r.exitTime is null
              and r.status <> com.example.chagok.Parking_record.model.entity.RecordStatus.EXITING
            order by r.entryTime desc
            """)
    List<ParkingRecordEntity> findOpenRecordsBySeat(@Param("seatId") Long seatId);

    // 회원용: 내 차량들의 아직 출차하지 않은 기록 (요금 계산에 지점이 필요해서 지점까지 한 번에)
    @Query("""
            select r from ParkingRecordEntity r
            join fetch r.vehicle
            join fetch r.branch
            where r.vehicle.vehicleId in :vehicleIds
              and r.exitTime is null
            order by r.entryTime desc
            """)
    List<ParkingRecordEntity> findOpenRecordsByVehicles(@Param("vehicleIds") List<Long> vehicleIds);
}
