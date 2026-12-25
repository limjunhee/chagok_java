package com.example.chagok.parking_zone.repository;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.parking_zone.model.entity.ZoneEntity;

import java.util.List;
import java.util.Optional;

public interface ZoneRepository extends JpaRepository<ZoneEntity, Long> {

    List<ZoneEntity> findAllByFloor_FloorId(Long floorId);

    // A 구역처럼 여러 층에서 같은 이름을 쓸 수 있으므로 층 ID와 구역명을 함께 조회합니다.
    Optional<ZoneEntity> findByFloor_FloorIdAndZoneName(Long floorId, String zoneName);

    boolean existsByFloor_FloorIdAndZoneName(Long floorId, String zoneName);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select z from ZoneEntity z where z.zoneId = :zoneId")
    Optional<ZoneEntity> findByIdForUpdate(@Param("zoneId") Long zoneId);
}
