package com.example.chagok.parking_seat.repository;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.parking_seat.model.entity.SeatEntity;

import java.util.List;
import java.util.Optional;

public interface SeatRepository extends JpaRepository<SeatEntity, Long> {

    @Query("select s from SeatEntity s where s.zone.zoneId = :zoneId and s.retiredAt is null")
    List<SeatEntity> findAllByZone_ZoneId(@Param("zoneId") Long zoneId);

    @Query("select s from SeatEntity s where s.zone.floor.floorId = :floorId and s.retiredAt is null")
    List<SeatEntity> findAllByZone_Floor_FloorId(@Param("floorId") Long floorId);

    @Query("""
            select case when count(s) > 0 then true else false end
            from SeatEntity s
            where s.zone.zoneId = :zoneId
              and s.seatNo = :seatNo
              and s.retiredAt is null
            """)
    boolean existsByZone_ZoneIdAndSeatNo(@Param("zoneId") Long zoneId, @Param("seatNo") String seatNo);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from SeatEntity s
            join fetch s.zone z
            join fetch z.floor f
            join fetch f.branch
            where s.seatId = :seatId
            """)
    Optional<SeatEntity> findByIdForUpdate(@Param("seatId") Long seatId);
}
