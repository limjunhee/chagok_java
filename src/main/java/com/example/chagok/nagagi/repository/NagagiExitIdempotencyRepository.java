package com.example.chagok.nagagi.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.nagagi.entity.NagagiExitIdempotencyEntity;

public interface NagagiExitIdempotencyRepository extends JpaRepository<NagagiExitIdempotencyEntity, Long> {

    Optional<NagagiExitIdempotencyEntity> findByAdminIdAndSessionIdAndDetectionIdAndRequestId(
            Long adminId, String sessionId, String detectionId, String requestId);
}
