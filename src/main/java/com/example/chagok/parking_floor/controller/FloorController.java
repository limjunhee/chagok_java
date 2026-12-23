package com.example.chagok.parking_floor.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.service.FloorService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.chagok.config.jwt.LoginUser;

// 층 관련 HTTP 요청을 받아 서비스에 전달
@RestController
@RequiredArgsConstructor
public class FloorController {

    private final FloorService floorService;

    // 5. 층 생성 (body에 branchId 포함, 자기 지점만)
    @PostMapping("/post_floor")
    public ResponseEntity<FloorDto> postFloor(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody FloorDto dto) {
        return ResponseEntity.status(HttpStatus.CREATED).body(floorService.createFloor(loginUser, dto));
    }

    // 6. 층 하나 불러오기
    @GetMapping("/get_floor")
    public FloorDto getFloor(@RequestParam("floorId") Long floorId) {
        return floorService.getFloor(floorId);
    }

    // 7. 한 지점의 층 전체 불러오기
    @GetMapping("/get_floorAll")
    public List<FloorDto> getFloorAll(@RequestParam("branchId") Long branchId) {
        return floorService.getFloorAll(branchId);
    }

    // 8. 층 정보 수정 (자기 지점 층만)
    @PatchMapping("/patch_floor")
    public FloorDto patchFloor(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("floorId") Long floorId,
            @RequestBody FloorDto dto) {
        return floorService.updateFloor(loginUser, floorId, dto);
    }

    // 9. 층 활성화 여부 전환 (자기 지점 층만)
    @PatchMapping("/active_floor")
    public FloorDto activeFloor(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("floorId") Long floorId,
            @RequestBody ActiveRequest request) {
        return floorService.changeActive(loginUser, floorId, request.active());
    }

    // 사용 여부를 true 또는 false로 전달
    public record ActiveRequest(Boolean active) {
    }
}
