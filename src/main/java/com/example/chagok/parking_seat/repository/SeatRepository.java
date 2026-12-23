package com.example.chagok.parking_seat.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.parking_seat.model.entity.SeatEntity;

import java.util.List;

public interface SeatRepository extends JpaRepository<SeatEntity, Long> {

    List<SeatEntity> findAllByZone_ZoneId(Long zoneId);

    List<SeatEntity> findAllByZone_Floor_FloorId(Long floorId);

    boolean existsByZone_ZoneIdAndSeatNo(Long zoneId, String seatNo);
}
