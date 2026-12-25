package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.admin.model.entity.WookSeatPhotoAnalysisEntity;

public interface WookSeatPhotoAnalysisRepository extends JpaRepository<WookSeatPhotoAnalysisEntity, String> {

    Optional<WookSeatPhotoAnalysisEntity> findByAdminIdAndRequestId(Long adminId, String requestId);

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("""
            update WookSeatPhotoAnalysisEntity a
            set a.latest = false,
                a.updatedAt = :now
            where a.zoneId = :zoneId
              and a.latest = true
            """)
    int clearLatestForZone(@Param("zoneId") Long zoneId, @Param("now") LocalDateTime now);
}
