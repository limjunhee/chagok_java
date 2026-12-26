package com.example.chagok.nagagi.repository;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.register.model.entity.RegisterEntity;

/**
 * 기존 Repository 파일을 수정하지 않고 나가기 도메인에서 필요한
 * 잠금/연관 조회만 모아둔 전용 JPA 저장소.
 */
public interface NagagiDomainQueryRepository extends JpaRepository<ParkingRecordEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ParkingRecordEntity r where r.recordId = :recordId")
    Optional<ParkingRecordEntity> findRecordByIdForUpdate(@Param("recordId") Long recordId);

    @Query("""
            select r from ParkingRecordEntity r
            join fetch r.branch
            join fetch r.vehicle
            left join fetch r.seat
            where r.branch.branchId = :branchId
              and r.vehicle.vehicleId = :vehicleId
              and r.exitTime is null
            order by r.entryTime desc, r.recordId desc
            """)
    List<ParkingRecordEntity> findOpenRecordsWithDetails(
            @Param("branchId") Long branchId,
            @Param("vehicleId") Long vehicleId);

    @Query("""
            select reg from RegisterEntity reg
            join fetch reg.member
            where reg.vehicle.vehicleId = :vehicleId
              and reg.status = com.example.chagok.register.model.entity.RegisterStatus.APPROVED
            order by reg.registeredAt asc, reg.registerId asc
            """)
    List<RegisterEntity> findApprovedRegistersByVehicleId(@Param("vehicleId") Long vehicleId);

    @Query("""
            select p from PushInstallationEntity p
            where p.memberId = :memberId
            order by p.updatedAt desc, p.installationId asc
            """)
    List<PushInstallationEntity> findPushInstallationsByMemberId(@Param("memberId") Long memberId);

    @Query("""
            select p from PaymentEntity p
            where p.record.recordId = :recordId
              and p.status = com.example.chagok.payment.model.entity.PaymentStatus.READY
            order by p.createdAt desc
            """)
    List<PaymentEntity> findReadyPaymentsByRecordId(@Param("recordId") Long recordId);
}
