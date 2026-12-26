package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.admin.model.entity.WookExitSessionEntity;

public interface WookExitSessionRepository extends JpaRepository<WookExitSessionEntity, String> {

    Optional<WookExitSessionEntity> findFirstByAdminIdAndBranchIdOrderByCreatedAtDesc(
            Long adminId, Long branchId);

    @Query("""
            select s
            from WookExitSessionEntity s
            where (s.mediaPath is not null or s.timelinePath is not null)
              and s.mediaExpiresAt is not null
              and s.mediaExpiresAt <= :now
              and s.status in ('COMPLETED', 'FAILED', 'CANCELED')
            order by s.mediaExpiresAt asc
            """)
    List<WookExitSessionEntity> findSessionsWithExpiredMedia(@Param("now") LocalDateTime now);

    @Query("""
            select s
            from WookExitSessionEntity s
            where (s.mediaPath is not null or s.timelinePath is not null)
              and s.status in ('COMPLETED', 'FAILED', 'CANCELED')
            order by s.finishedAt asc, s.createdAt asc
            """)
    List<WookExitSessionEntity> findFinishedSessionsWithMediaOldestFirst();
}
