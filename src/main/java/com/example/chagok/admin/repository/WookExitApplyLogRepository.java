package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.admin.model.entity.WookExitApplyLogEntity;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import jakarta.persistence.LockModeType;

public interface WookExitApplyLogRepository extends JpaRepository<WookExitApplyLogEntity, String> {

    List<WookExitApplyLogEntity> findAllBySessionIdOrderByAppliedAtAscSourceSeqAsc(String sessionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from WookExitApplyLogEntity l where l.sessionId = :sessionId and l.eventId = :eventId")
    Optional<WookExitApplyLogEntity> findBySessionIdAndEventIdForUpdate(
            @Param("sessionId") String sessionId,
            @Param("eventId") String eventId);

    Optional<WookExitApplyLogEntity> findBySessionIdAndSourceSeq(String sessionId, long sourceSeq);

    Optional<WookExitApplyLogEntity> findBySessionIdAndSourceEventKey(String sessionId, String sourceEventKey);

    @Query("""
            select l
            from WookExitApplyLogEntity l
            where l.sessionId = :sessionId
              and l.parkingRecordId = :parkingRecordId
              and l.applyStatus in ('APPLIED', 'UNDONE')
            """)
    Optional<WookExitApplyLogEntity> findActiveOrUndoneBySessionAndRecord(
            @Param("sessionId") String sessionId,
            @Param("parkingRecordId") Long parkingRecordId);

    // 초기 조회·점유 정리용: 구역 내 주차면별 물리적 점유 미출차 기록 전체 조회 (EXITING·종료 기록 제외)
    // PARKED 외에 ENTERED/NEEDS_CHECK 등 상태가 불명확한 미출차 기록도 함께 탐지해 충돌 사유를 판별한다.
    @Query("""
            select r
            from ParkingRecordEntity r
            join fetch r.vehicle v
            join fetch r.seat s
            join fetch r.branch b
            where s.seatId in :seatIds
              and r.exitTime is null
              and r.status <> com.example.chagok.Parking_record.model.entity.RecordStatus.EXITING
            order by r.entryTime desc, r.recordId desc
            """)
    List<ParkingRecordEntity> findPhysicallyOccupyingOpenRecordsBySeatIds(@Param("seatIds") Collection<Long> seatIds);

    // 기존 UNKNOWN 비제외 주차면 정리용 비관적 잠금 조회
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s
            from SeatEntity s
            join fetch s.zone z
            join fetch z.floor f
            join fetch f.branch b
            where s.retiredAt is null
              and s.occupancyStatus = com.example.chagok.parking_seat.model.entity.OccupancyStatus.UNKNOWN
              and (:zoneId is null or z.zoneId = :zoneId)
            order by s.seatId asc
            """)
    List<SeatEntity> findNonRetiredUnknownSeatsForUpdate(@Param("zoneId") Long zoneId);

    // 차량별 현재 PARKED 미출차 기록 개수 검사 (중복 PARKED 충돌 판별)
    @Query("""
            select r.vehicle.vehicleId, count(r)
            from ParkingRecordEntity r
            where r.vehicle.vehicleId in :vehicleIds
              and r.exitTime is null
              and r.status = com.example.chagok.Parking_record.model.entity.RecordStatus.PARKED
            group by r.vehicle.vehicleId
            """)
    List<Object[]> countOpenParkedRecordsByVehicleIds(@Param("vehicleIds") Collection<Long> vehicleIds);

    // 특정 주차면 집합을 현재 seat로 가리키는 차량 조회 (차량 연결 충돌 검사)
    @Query("""
            select v
            from VehicleEntity v
            join fetch v.seat s
            where s.seatId in :seatIds
            """)
    List<VehicleEntity> findVehiclesPointingToSeats(@Param("seatIds") Collection<Long> seatIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from VehicleEntity v where v.vehicleId = :vehicleId")
    Optional<VehicleEntity> findVehicleByIdForUpdate(@Param("vehicleId") Long vehicleId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select r
            from ParkingRecordEntity r
            join fetch r.branch
            join fetch r.vehicle
            left join fetch r.seat
            where r.recordId = :recordId
            """)
    Optional<ParkingRecordEntity> findParkingRecordByIdForUpdate(@Param("recordId") Long recordId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update VehicleEntity v
            set v.seat = null,
                v.updatedAt = :updatedAt
            where v.vehicleId = :vehicleId
              and v.seat.seatId = :seatId
            """)
    int clearVehicleSeatIfMatching(
            @Param("vehicleId") Long vehicleId,
            @Param("seatId") Long seatId,
            @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update VehicleEntity v
            set v.seat = :seat,
                v.updatedAt = :updatedAt
            where v.vehicleId = :vehicleId
              and v.seat is null
            """)
    int restoreVehicleSeatIfUnlinked(
            @Param("vehicleId") Long vehicleId,
            @Param("seat") SeatEntity seat,
            @Param("updatedAt") LocalDateTime updatedAt);
}
