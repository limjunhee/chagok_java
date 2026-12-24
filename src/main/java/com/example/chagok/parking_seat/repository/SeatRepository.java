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

    List<SeatEntity> findAllByZone_ZoneId(Long zoneId);

    List<SeatEntity> findAllByZone_Floor_FloorId(Long floorId);

    boolean existsByZone_ZoneIdAndSeatNo(Long zoneId, String seatNo);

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
