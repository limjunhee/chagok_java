package com.example.chagok.vehicle.repository;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.vehicle.model.entity.VehicleEntity;

import java.util.Optional;

public interface VehicleRepository extends JpaRepository<VehicleEntity, Long> {

    Optional<VehicleEntity> findByPlateNumber(String plateNumber);

    boolean existsByPlateNumber(String plateNumber);
    boolean existsBySeat_SeatIdAndVehicleIdNot(Long seatId, Long vehicleId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from VehicleEntity v where v.vehicleId = :vehicleId")
    Optional<VehicleEntity> findByIdForUpdate(@Param("vehicleId") Long vehicleId);

    // 띄어쓰기 무시하고 번호판으로 차량 찾기 (12가3456 = 12가 3456)
    @Query("select v from VehicleEntity v where replace(v.plateNumber, ' ', '') = :plate")
    Optional<VehicleEntity> findByPlateIgnoreSpace(@Param("plate") String plate);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from VehicleEntity v where replace(v.plateNumber, ' ', '') = :plate")
    Optional<VehicleEntity> findByPlateIgnoreSpaceForUpdate(@Param("plate") String plate);
}
