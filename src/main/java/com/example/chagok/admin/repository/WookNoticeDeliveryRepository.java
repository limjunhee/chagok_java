package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.admin.model.entity.WookNoticeDeliveryEntity;

public interface WookNoticeDeliveryRepository extends JpaRepository<WookNoticeDeliveryEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from WookNoticeDeliveryEntity d where d.deliveryId = :deliveryId")
    Optional<WookNoticeDeliveryEntity> findByIdForUpdate(@Param("deliveryId") Long deliveryId);

    List<WookNoticeDeliveryEntity> findAllBySendIdOrderByDeliveryIdAsc(String sendId);

    List<WookNoticeDeliveryEntity> findAllBySendIdAndMemberIdInOrderByDeliveryIdAsc(
            String sendId, List<Long> memberIds);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update WookNoticeDeliveryEntity d
            set d.status = 'UNKNOWN',
                d.errorCode = 'DISPATCH_INTERRUPTED',
                d.errorMessage = '발송 처리 중 중단되어 결과를 확인할 수 없습니다.',
                d.updatedAt = :now
            where d.sendId = :sendId
              and d.status = 'DISPATCHING'
            """)
    int markDispatchingAsUnknown(@Param("sendId") String sendId, @Param("now") LocalDateTime now);
}
