package com.example.chagok.parking_floor.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;

import lombok.RequiredArgsConstructor;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;

// 층 생성·조회·수정·활성화 전환 로직
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FloorService {

    private final FloorRepository floorRepository;
    private final BranchRepository branchRepository;
    private final AccessChecker accessChecker;

    // 5. 층 생성 (항상 활성 상태로 생성)
    @Transactional
    public FloorDto createFloor(LoginUser loginUser, FloorDto dto) {
        if (dto.getFloorName() == null || dto.getFloorName().isBlank() || dto.getFloorOrder() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "floorName, floorOrder가 필요합니다.");
        }
        BranchEntity branch = findBranch(dto.getBranchId());
        
        accessChecker.checkAdminBranch(loginUser, branch.getBranchId()); // 자기 지점에만 층 추가

        if (floorRepository.existsByBranch_BranchIdAndFloorName(branch.getBranchId(), dto.getFloorName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 지점에 같은 이름의 층이 있습니다.");
        }
        dto.setFloorId(null); // 새로 만드는 것이므로 id는 DB가 정함
        if (dto.getFloorType() == null) {
            dto.setFloorType(FloorType.NORMAL); // 기본값: 일반층
        }
        return FloorDto.entityToDto(floorRepository.save(dto.dtoToEntity(branch)));
    }

    // 6. 층 하나 불러오기
    public FloorDto getFloor(Long floorId) {
        return FloorDto.entityToDto(findFloor(floorId));
    }

    // 7. 한 지점의 층 전체 불러오기
    public List<FloorDto> getFloorAll(Long branchId) {
        findBranch(branchId);
        return floorRepository.findAllByBranch_BranchIdOrderByFloorOrderAsc(branchId).stream()
                .map(FloorDto::entityToDto)
                .toList();
    }

    // 8. 층 정보 수정 (보낸 값만 수정, 지점·활성화 여부는 제외)
    @Transactional
    public FloorDto updateFloor(LoginUser loginUser, Long floorId, FloorDto dto) {
        FloorEntity floor = findFloor(floorId);

        accessChecker.checkAdminBranch(loginUser, floor.getBranch().getBranchId()); // 자기 지점 층만 수정

        if (dto.getFloorName() != null && !dto.getFloorName().equals(floor.getFloorName())) {
            if (floorRepository.existsByBranch_BranchIdAndFloorName(floor.getBranch().getBranchId(), dto.getFloorName())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 지점에 같은 이름의 층이 있습니다.");
            }
            floor.setFloorName(dto.getFloorName());
        }
        if (dto.getFloorOrder() != null) floor.setFloorOrder(dto.getFloorOrder());
        if (dto.getFloorType() != null) floor.setFloorType(dto.getFloorType());
        if (dto.getDescription() != null) floor.setDescription(dto.getDescription());

        return FloorDto.entityToDto(floorRepository.saveAndFlush(floor));
    }

    // 9. 층 활성화 여부 전환 (사용 중지/재개)
    @Transactional
    public FloorDto changeActive(LoginUser loginUser, Long floorId, Boolean active) {
        if (active == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "active 값이 필요합니다.");
        }
        FloorEntity floor = findFloor(floorId);
        accessChecker.checkAdminBranch(loginUser, floor.getBranch().getBranchId()); // 자기 지점 층만 전환
        floor.setActive(active);
        return FloorDto.entityToDto(floorRepository.saveAndFlush(floor));
    }

    // 층을 찾고, 없으면 404
    private FloorEntity findFloor(Long floorId) {
        if (floorId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "floorId가 필요합니다.");
        }
        return floorRepository.findById(floorId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "층을 찾을 수 없습니다."));
    }

    // 지점을 찾고, 없으면 404
    private BranchEntity findBranch(Long branchId) {
        if (branchId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "branchId가 필요합니다.");
        }
        return branchRepository.findById(branchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "지점을 찾을 수 없습니다."));
    }
}
