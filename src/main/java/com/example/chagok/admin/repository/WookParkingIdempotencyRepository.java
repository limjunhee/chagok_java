package com.example.chagok.admin.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.admin.model.entity.WookParkingIdempotencyEntity;

public interface WookParkingIdempotencyRepository extends JpaRepository<WookParkingIdempotencyEntity, Long> {

    Optional<WookParkingIdempotencyEntity> findByAdminIdAndScopeAndRequestId(
            Long adminId, String scope, String requestId);
}
