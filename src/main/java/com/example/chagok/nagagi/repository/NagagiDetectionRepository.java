package com.example.chagok.nagagi.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.nagagi.entity.NagagiDetectionEntity;

public interface NagagiDetectionRepository extends JpaRepository<NagagiDetectionEntity, Long> {

    List<NagagiDetectionEntity> findAllBySessionIdOrderByIdAsc(String sessionId);

    Optional<NagagiDetectionEntity> findBySessionIdAndDetectionId(String sessionId, String detectionId);

    Optional<NagagiDetectionEntity> findBySessionIdAndSourceSeq(String sessionId, long sourceSeq);

    List<NagagiDetectionEntity> findAllByRecordId(Long recordId);
}
