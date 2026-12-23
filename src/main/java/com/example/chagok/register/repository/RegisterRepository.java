package com.example.chagok.register.repository;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;

import java.util.List;
import java.util.Optional;

public interface RegisterRepository extends JpaRepository<RegisterEntity, Long> {

    List<RegisterEntity> findAllByMember_MemberId(Long memberId);

    Optional<RegisterEntity> findByMember_MemberIdAndVehicle_VehicleId(Long memberId, Long vehicleId);

    boolean existsByMember_MemberIdAndVehicle_VehicleId(Long memberId, Long vehicleId);

    // 출차 정산: 차량의 주인 회원 (처음 등록한 회원, 등급 무료 시간 계산용)
    Optional<RegisterEntity> findFirstByVehicle_VehicleIdOrderByRegisteredAtAsc(Long vehicleId);

    // 관리자 승인 화면: 회원·차량을 한 번에 같이 조회 (최근 신청 순)
    @EntityGraph(attributePaths = { "member", "vehicle" })
    List<RegisterEntity> findAllByOrderByRegisteredAtDesc();

    @EntityGraph(attributePaths = { "member", "vehicle" })
    List<RegisterEntity> findAllByStatusOrderByRegisteredAtDesc(RegisterStatus status);

    // 승인 대기 개수 (사이드바 배지)
    long countByStatus(RegisterStatus status);
}
