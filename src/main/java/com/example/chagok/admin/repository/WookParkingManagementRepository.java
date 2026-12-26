package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import jakarta.persistence.LockModeType;

public interface WookParkingManagementRepository extends Repository<SeatEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select z
            from ZoneEntity z
            join fetch z.floor f
            join fetch f.branch
            where z.zoneId = :zoneId
            """)
    Optional<ZoneEntity> findZoneByIdForUpdate(@Param("zoneId") Long zoneId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s
            from SeatEntity s
            where s.zone.zoneId = :zoneId
            order by s.seatId asc
            """)
    List<SeatEntity> findActiveSeatsByZoneForUpdate(@Param("zoneId") Long zoneId);

    @Query("""
            select r
            from ParkingRecordEntity r
            join fetch r.vehicle v
            join fetch r.seat s
            where s.seatId in :seatIds
              and r.exitTime is null
              and r.status <> com.example.chagok.Parking_record.model.entity.RecordStatus.EXITING
            order by r.entryTime desc, r.recordId desc
            """)
    List<ParkingRecordEntity> findOpenRecordsBySeatIds(@Param("seatIds") List<Long> seatIds);

    @Query("""
            select v
            from VehicleEntity v
            join fetch v.seat s
            where s.seatId in :seatIds
            """)
    List<VehicleEntity> findVehiclesPointingToSeats(@Param("seatIds") List<Long> seatIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from VehicleEntity v where v.vehicleId = :vehicleId")
    Optional<VehicleEntity> findVehicleByIdForUpdate(@Param("vehicleId") Long vehicleId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ParkingRecordEntity r where r.recordId = :recordId")
    Optional<ParkingRecordEntity> findRecordByIdForUpdate(@Param("recordId") Long recordId);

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
}
