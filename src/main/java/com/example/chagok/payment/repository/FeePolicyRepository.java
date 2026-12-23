package com.example.chagok.payment.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.payment.model.entity.FeePolicyEntity;

public interface FeePolicyRepository extends JpaRepository<FeePolicyEntity, Long> {

    // 지점의 요금 규칙 (지점마다 한 줄)
    Optional<FeePolicyEntity> findByBranch_BranchId(Long branchId);
}