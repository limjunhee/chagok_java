package com.example.chagok.notification.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.notification.model.entity.NotificationEntity;

// JpaRepository<엔티티, PK 타입>
public interface NotificationRepository extends JpaRepository<NotificationEntity, Long>{
    
    //한 관리자의 최근 알림 50개 (최신순)
    List<NotificationEntity> findTop50ByAdminIdOrderByNotificationIdDesc(Long adminId);

    // 한 관리자의 안 읽은 알림 개수
    long countByAdminIdAndReadFalse(Long adminId);

    // 한 관리자의 안 읽은 알림을 한 번에 읽음 처리 (바뀐 개수 반환)
    @Modifying
    @Query("update NotificationEntity n set n.read = true where n.adminId = :adminId and n.read = false")
    int markAllRead(@Param("adminId") Long adminId);

}
