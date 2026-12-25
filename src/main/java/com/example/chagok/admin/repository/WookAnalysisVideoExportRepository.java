package com.example.chagok.admin.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.admin.model.entity.WookAnalysisVideoExportEntity;

public interface WookAnalysisVideoExportRepository extends JpaRepository<WookAnalysisVideoExportEntity, String> {

    Optional<WookAnalysisVideoExportEntity> findByExportIdAndAnalysisTypeAndSessionId(
            String exportId, String analysisType, String sessionId);

    Optional<WookAnalysisVideoExportEntity> findFirstByAnalysisTypeAndSessionIdAndResultHashAndStatusInOrderByCreatedAtDesc(
            String analysisType, String sessionId, String resultHash, List<String> statuses);

    List<WookAnalysisVideoExportEntity> findAllByAnalysisTypeAndSessionIdAndStatusIn(
            String analysisType, String sessionId, List<String> statuses);

    List<WookAnalysisVideoExportEntity> findByStatusIn(List<String> statuses);

    List<WookAnalysisVideoExportEntity> findByStatusAndExpiresAtLessThanEqualOrderByExpiresAtAsc(
            String status, LocalDateTime now);

    List<WookAnalysisVideoExportEntity> findByStatusOrderByCompletedAtAscCreatedAtAsc(String status);
}
