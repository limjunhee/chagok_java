package com.example.chagok.parking_floor.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.parking_floor.model.entity.FloorEntity;

// JpaRepository<엔티티, PK 타입>
public interface FloorRepository extends JpaRepository<FloorEntity, Long> {

    // 한 지점의 모든 층을 층 순서대로 조회
    List<FloorEntity> findAllByBranch_BranchIdOrderByFloorOrderAsc(Long branchId);

    // 층 이름은 지점마다 같을 수 있으므로 지점 ID와 층 이름을 함께 조회합니다.
    // 일괄 등록에서 같은 층을 재사용하고, 조회 결과가 비어 있을 때 새로 생성합니다.
    Optional<FloorEntity> findByBranch_BranchIdAndFloorName(Long branchId, String floorName);

    // 같은 지점 안에서 층 이름 중복 확인
    boolean existsByBranch_BranchIdAndFloorName(Long branchId, String floorName);
}
