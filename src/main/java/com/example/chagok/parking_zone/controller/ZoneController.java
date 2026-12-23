package com.example.chagok.parking_zone.controller;

import com.example.chagok.parking_zone.repository.dto.ZoneDto;
import com.example.chagok.parking_zone.service.ZoneService;
import com.example.chagok.config.jwt.LoginUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

// 구역 관련 HTTP 요청을 받아 서비스에 전달합니다.
@RestController
@RequiredArgsConstructor
public class ZoneController {

    private final ZoneService zoneService;

    // 층에 새 주차 구역을 등록합니다.
    @PostMapping("/post_zone")
    public ResponseEntity<ZoneDto> postZone(@AuthenticationPrincipal LoginUser loginUser, @RequestBody CreateRequest request) {
        ZoneDto zone = zoneService.createZone(loginUser, request.floorId(), request.zoneName(), request.description());
        return ResponseEntity.status(HttpStatus.CREATED).body(zone);
    }

    // 해당 층의 구역 목록을 조회합니다.
    @GetMapping("/get_zone")
    public List<ZoneDto> getZones(@RequestParam("floorId") Long floorId) {
        return zoneService.getZones(floorId);
    }

    // [수정] 구역 이름과 설명을 수정합니다. (전달된 값만 선택 수정)
    @PatchMapping("/patch_zone")
    public ZoneDto patchZone(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("zoneId") Long zoneId, @RequestBody UpdateRequest request) {
        // [수정] request.description() 파라미터 추가 전달
        return zoneService.updateZone(loginUser, zoneId, request.zoneName(), request.description());
    }

    // 구역 사용을 중지하거나 재개합니다.
    @PatchMapping("/active_zone")
    public ZoneDto activeZone(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("zoneId") Long zoneId, @RequestBody ActiveRequest request) {
        return zoneService.changeActive(loginUser, zoneId, request.active());
    }

    // 구역 등록 요청 데이터입니다.
    public record CreateRequest(Long floorId, String zoneName, String description) {
    }

    // [수정] 수정할 구역 이름과 설명을 전달합니다. (description 필드 추가)
    public record UpdateRequest(String zoneName, String description) {
    }

    // 사용 여부를 true 또는 false로 전달합니다.
    public record ActiveRequest(Boolean active) {
    }
}