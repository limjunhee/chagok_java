package com.example.chagok.register.controller;

import com.example.chagok.vehicle.model.dto.VehicleDto;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.register.model.dto.RegisterApprovalDto;
import com.example.chagok.register.model.dto.RegisterDto;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.register.service.RegisterService;

import org.springframework.security.core.annotation.AuthenticationPrincipal;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

// 회원의 차량 등록 관계에 대한 HTTP 요청을 처리합니다.
@RestController
@RequiredArgsConstructor
public class RegisterController {

    private final RegisterService registerService;

    // 회원에게 등록된 차량 정보를 조회합니다.
    @GetMapping("/get_register")
    public List<VehicleDto> getRegister(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("memberId") Long memberId) {
        return registerService.getRegisteredVehicles(loginUser, memberId);
    }

    // 회원과 차량의 등록 관계를 추가합니다.
    @PostMapping("/post_register")
    public ResponseEntity<RegisterDto> postRegister(@AuthenticationPrincipal LoginUser loginUser, @RequestBody CreateRequest request) {
        RegisterDto register = registerService.createRegister(loginUser, request.memberId(), request.vehicleId());
        return ResponseEntity.status(HttpStatus.CREATED).body(register);
    }

    // 관리자: 차량 등록 신청 목록 (?status=PENDING / APPROVED / REJECTED, 없으면 전체)
    @GetMapping("/get_registerAll")
    public List<RegisterApprovalDto> getRegisterAll(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(value = "status", required = false) RegisterStatus status) {
        return registerService.getRegisterAll(loginUser, status);
    }

    // 관리자: 승인 대기 개수 (사이드바 배지)
    @GetMapping("/get_registerPendingCount")
    public long getRegisterPendingCount(@AuthenticationPrincipal LoginUser loginUser) {
        return registerService.countPending(loginUser);
    }

    // 관리자: 승인·반려 (반려는 rejectReason 필수)
    @PatchMapping("/patch_registerStatus")
    public RegisterApprovalDto patchRegisterStatus(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("registerId") Long registerId, @RequestBody StatusRequest request) {
        return registerService.changeStatus(loginUser, registerId, request.status(), request.rejectReason());
    }

    // 관리자: 회원-차량 등록 관계만 해제합니다. 차량·주차기록·결제기록·회원 정보는 그대로 유지 (성공 시 204)
    @DeleteMapping("/delete_register")
    public ResponseEntity<Void> deleteRegister(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("registerId") Long registerId) {
        registerService.deleteRegister(loginUser, registerId);
        return ResponseEntity.noContent().build();
    }

    // 연결할 회원 ID와 차량 ID를 전달합니다.
    public record CreateRequest(Long memberId, Long vehicleId) {
    }

    // 승인·반려 요청 본문
    public record StatusRequest(RegisterStatus status, String rejectReason) {
    }
}
