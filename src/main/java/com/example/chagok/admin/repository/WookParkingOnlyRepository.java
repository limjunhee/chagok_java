package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.parking_seat.model.entity.SeatEntity;

public interface WookParkingOnlyRepository extends Repository<ParkingRecordEntity, Long> {

    @Query("""
            select distinct r.seat.seatId
            from ParkingRecordEntity r
            where r.seat is not null
              and r.seat.zone.zoneId = :zoneId
              and r.exitTime is null
              and r.status <> com.example.chagok.Parking_record.model.entity.RecordStatus.EXITING
            """)
    List<Long> findOpenRecordSeatIdsByZoneId(@Param("zoneId") Long zoneId);

    @Query("""
            select r
            from ParkingRecordEntity r
            join fetch r.branch b
            join fetch r.vehicle v
            join fetch r.seat s
            join fetch s.zone z
            join fetch z.floor f
            where b.branchId = :branchId
              and f.floorId = :floorId
              and z.zoneId = :zoneId
              and r.exitTime is null
              and r.status <> com.example.chagok.Parking_record.model.entity.RecordStatus.EXITING
            order by r.entryTime desc, r.recordId desc
            """)
    List<ParkingRecordEntity> findOpenRecordsByZone(
            @Param("branchId") Long branchId,
            @Param("floorId") Long floorId,
            @Param("zoneId") Long zoneId);

    @Query("""
            select case when count(r) > 0 then true else false end
            from ParkingRecordEntity r
            where r.vehicle.vehicleId = :vehicleId
              and r.exitTime is null
            """)
    boolean existsOpenRecordByVehicleId(@Param("vehicleId") Long vehicleId);

    @Query("""
            select case when count(r) > 0 then true else false end
            from ParkingRecordEntity r
            where r.seat.seatId = :seatId
              and r.exitTime is null
              and r.status <> com.example.chagok.Parking_record.model.entity.RecordStatus.EXITING
            """)
    boolean existsOpenRecordBySeatId(@Param("seatId") Long seatId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update VehicleEntity v
            set v.seat = :seat,
                v.updatedAt = :updatedAt
            where v.vehicleId = :vehicleId
            """)
    int updateVehicleSeat(
            @Param("vehicleId") Long vehicleId,
            @Param("seat") SeatEntity seat,
            @Param("updatedAt") LocalDateTime updatedAt);
}
