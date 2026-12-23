package com.example.chagok.vehicle.controller;

import com.example.chagok.vehicle.model.dto.VehicleDto;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.service.VehicleService;
import com.example.chagok.config.jwt.LoginUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

// 차량 관련 HTTP 요청을 받아 서비스에 전달합니다.
@RestController
@RequiredArgsConstructor
public class VehicleController {

    private final VehicleService vehicleService;

    // 새 차량을 등록합니다.
    @PostMapping("/post_vehicle")
    public ResponseEntity<VehicleDto> postVehicle(@AuthenticationPrincipal LoginUser loginUser, @RequestBody CreateRequest request) {
        VehicleDto vehicle = vehicleService.createVehicle(loginUser, request.plateNumber(), request.vehicleSize(), request.vehicleType());
        return ResponseEntity.status(HttpStatus.CREATED).body(vehicle);
    }

    // 차량의 현재 주차면 ID를 조회합니다.
    @GetMapping("/get_vehicle")
    public VehicleLocationResponse getVehicle(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("vehicleId") Long vehicleId) {
        VehicleDto vehicle = vehicleService.getVehicle(loginUser, vehicleId);
        return new VehicleLocationResponse(vehicle.getVehicleId(), vehicle.getSeatId());
    }

    // 차량 번호·크기·유형을 수정합니다.
    @PatchMapping("/patch_vehicle")
    public VehicleDto patchVehicle(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("vehicleId") Long vehicleId, @RequestBody UpdateRequest request) {
        return vehicleService.updateVehicle(loginUser, vehicleId, request.plateNumber(), request.vehicleSize(), request.vehicleType());
    }

    // 차량을 삭제하고 성공 시 204 응답을 반환합니다.
    @DeleteMapping("/delete_vehicle")
    public ResponseEntity<Void> deleteVehicle(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("vehicleId") Long vehicleId) {
        vehicleService.deleteVehicle(loginUser, vehicleId);
        return ResponseEntity.noContent().build();
    }

    // 차량 등록 요청 데이터입니다.
    public record CreateRequest(String plateNumber, String vehicleSize, VehicleType vehicleType) {
    }

    // 차량 수정 요청 데이터입니다.
    public record UpdateRequest(String plateNumber, String vehicleSize, VehicleType vehicleType) {
    }

    // 차량 ID와 현재 주차면 ID를 반환합니다.
    public record VehicleLocationResponse(Long vehicleId, Long seatId) {
    }
}
