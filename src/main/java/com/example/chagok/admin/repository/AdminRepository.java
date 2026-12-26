package com.example.chagok.admin.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.admin.model.entity.AdminEntity;

import java.util.List;

// JpaRepository<엔티티, PK 타입>
public interface AdminRepository extends JpaRepository<AdminEntity, Long> {

    // 로그인할 때 아이디로 관리자 조회
    Optional<AdminEntity> findByLoginId(String loginId);

    // 관리자 등록할 때 아이디 중복 확인
    boolean existsByLoginId(String loginId);

    // 한 지점의 관리자 전체 (알림 받을 사람 찾기)
    List<AdminEntity> findAllByBranch_BranchId(Long branchId);

    // 주간 보고서 자동 전송을 켜 둔 관리자 전체
    List<AdminEntity> findAllByReportMailEnabledTrue();
}
