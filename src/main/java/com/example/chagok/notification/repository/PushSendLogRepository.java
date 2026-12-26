package com.example.chagok.notification.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.notification.model.entity.PushSendLogEntity;

public interface PushSendLogRepository extends JpaRepository<PushSendLogEntity, Long> {

    List<PushSendLogEntity> findAllByBatchIdOrderByLogIdAsc(String batchId);

    List<PushSendLogEntity> findAllByRecordIdAndMessageTypeOrderByLogIdAsc(Long recordId, String messageType);

    boolean existsByRecordIdAndMessageType(Long recordId, String messageType);
}
