package com.example.chagok.nagagi.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.nagagi.entity.NagagiSessionEntity;

public interface NagagiSessionRepository extends JpaRepository<NagagiSessionEntity, String> {

    Optional<NagagiSessionEntity> findByAdminIdAndBranchIdAndRequestId(
            Long adminId, Long branchId, String requestId);

    Optional<NagagiSessionEntity> findFirstByAdminIdAndBranchIdOrderByCreatedAtDesc(
            Long adminId, Long branchId);

    List<NagagiSessionEntity> findByAnalysisStatusIn(List<String> statuses);

    @Query("""
            select s from NagagiSessionEntity s
            where s.mediaPath is not null
              and s.mediaExpiresAt is not null
              and s.mediaExpiresAt <= :now
            order by s.mediaExpiresAt asc
            """)
    List<NagagiSessionEntity> findSessionsWithExpiredMedia(@Param("now") LocalDateTime now);

    @Query("""
            select s from NagagiSessionEntity s
            where s.mediaPath is not null
              and s.analysisStatus in ('COMPLETED', 'FAILED', 'CANCELED', 'EXPIRED')
            order by coalesce(s.finishedAt, s.createdAt) asc
            """)
    List<NagagiSessionEntity> findFinishedSessionsWithMediaOldestFirst();

    @Query("""
            select s from NagagiSessionEntity s
            where s.analysisStatus in ('COMPLETED', 'FAILED', 'CANCELED')
              and s.finishedAt is not null
              and s.finishedAt <= :cutoff
            order by s.finishedAt asc
            """)
    List<NagagiSessionEntity> findSessionsEligibleForExpiration(@Param("cutoff") LocalDateTime cutoff);
}
