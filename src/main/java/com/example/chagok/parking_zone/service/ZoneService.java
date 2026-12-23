package com.example.chagok.parking_zone.service;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// 구역 정보 검증과 등록, 조회, 수정 로직을 처리합니다.
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ZoneService {

    private final ZoneRepository zoneRepository;
    private final EntityManager entityManager;
    private final AccessChecker accessChecker;

    // 층과 입력값, 이름 중복을 확인한 뒤 구역을 저장합니다.
    @Transactional
    public ZoneDto createZone(LoginUser loginUser, Long floorId, String zoneName, String description) {
        FloorEntity floor = findFloor(floorId);
        accessChecker.checkAdminBranch(loginUser, floor.getBranch().getBranchId());
        String name = validateName(zoneName);
        if (description != null && description.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "구역 설명은 100자 이하여야 합니다.");
        }
        if (zoneRepository.existsByFloor_FloorIdAndZoneName(floorId, name)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 층에 같은 구역명이 있습니다.");
        }
        return saveZone(new ZoneEntity(floor, name, description));
    }

    // 층의 구역 목록을 조회해 DTO로 변환합니다.
    public List<ZoneDto> getZones(Long floorId) {
        findFloor(floorId);
        return zoneRepository.findAllByFloor_FloorId(floorId).stream()
                .map(ZoneDto::from)
                .toList();
    }

    // [수정] 요청에 포함된 구역명과 설명을 각각 검증해 선택적으로 변경합니다.
    @Transactional
    public ZoneDto updateZone(LoginUser loginUser, Long zoneId, String zoneName, String description) {
        // [수정] 수정할 값이 둘 다 없는 경우 400 예외 반환
        if (zoneName == null && description == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "수정할 구역명 또는 설명이 필요합니다.");
        }

        ZoneEntity zone = findZone(zoneId);
        accessChecker.checkAdminBranch(loginUser, zone.getFloor().getBranch().getBranchId());
        
        // [수정] zoneName이 전달된 경우에만 이름 유효성, 중복 검사 후 변경
        if (zoneName != null) {
            String name = validateName(zoneName);
            if (!name.equals(zone.getZoneName())
                    && zoneRepository.existsByFloor_FloorIdAndZoneName(zone.getFloor().getFloorId(), name)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 층에 같은 구역명이 있습니다.");
            }
            zone.changeName(name);
        }

        // [수정] description이 전달된 경우에만 길이(100자 이하) 검사 후 변경
        if (description != null) {
            if (description.length() > 100) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "구역 설명은 100자 이하여야 합니다.");
            }
            zone.changeDescription(description);
        }

        return saveZone(zone);
    }

    // 전달받은 사용 여부를 구역에 반영합니다.
    @Transactional
    public ZoneDto changeActive(LoginUser loginUser, Long zoneId, Boolean active) {
        if (active == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "active 값이 필요합니다.");
        }
        ZoneEntity zone = findZone(zoneId);
        accessChecker.checkAdminBranch(loginUser, zone.getFloor().getBranch().getBranchId());
        zone.changeActive(active);
        return saveZone(zone);
    }

    // 구역을 조회하고, 없으면 404 오류를 반환합니다.
    private ZoneEntity findZone(Long zoneId) {
        return zoneRepository.findById(zoneId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "구역을 찾을 수 없습니다."));
    }

    // 층 ID의 입력 여부와 층 존재 여부를 확인합니다.
    private FloorEntity findFloor(Long floorId) {
        if (floorId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "floorId가 필요합니다.");
        }
        FloorEntity floor = entityManager.find(FloorEntity.class, floorId);
        if (floor == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "층을 찾을 수 없습니다.");
        }
        return floor;
    }

    // 구역명의 필수값과 길이를 검사하고 양끝 공백을 제거합니다.
    private String validateName(String zoneName) {
        if (zoneName == null || zoneName.isBlank() || zoneName.trim().length() > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "구역명은 1~10자여야 합니다.");
        }
        return zoneName.trim();
    }

    // 구역을 DB에 저장하고 제약 조건 위반을 409 오류로 처리합니다.
    private ZoneDto saveZone(ZoneEntity zone) {
        try {
            return ZoneDto.from(zoneRepository.saveAndFlush(zone));
        } catch (DataIntegrityViolationException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "구역명 중복 또는 연결된 층을 확인해 주세요.", exception);
        }
    }
}