package com.example.chagok.nagagi.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.nagagi.entity.NagagiPushDeliveryEntity;

public interface NagagiPushDeliveryRepository extends JpaRepository<NagagiPushDeliveryEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from NagagiPushDeliveryEntity d where d.deliveryId = :deliveryId")
    Optional<NagagiPushDeliveryEntity> findByIdForUpdate(@Param("deliveryId") Long deliveryId);

    List<NagagiPushDeliveryEntity> findAllByPushRequestIdOrderByDeliveryIdAsc(Long pushRequestId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update NagagiPushDeliveryEntity d
            set d.status = 'UNKNOWN',
                d.errorCode = 'DISPATCH_INTERRUPTED',
                d.errorMessage = '발송 처리 중 중단되어 결과를 확인할 수 없습니다.',
                d.updatedAt = :now
            where d.pushRequestId = :pushRequestId
              and d.status = 'DISPATCHING'
            """)
    int markDispatchingAsUnknown(@Param("pushRequestId") Long pushRequestId, @Param("now") LocalDateTime now);
}
