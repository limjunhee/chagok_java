package com.example.chagok.admin.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.admin.model.dto.AdminDto;
import com.example.chagok.admin.service.AdminService;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

// 관리자 관련 HTTP 요청을 받아 서비스에 전달
@RestController
@RequiredArgsConstructor
public class AdminController {

    private final AdminService adminService;

    // 33. 관리자 추가 (자기 지점에만)
    @PostMapping("/post_admin")
    public ResponseEntity<AdminDto> postAdmin(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody AdminDto dto) {
        return ResponseEntity.status(HttpStatus.CREATED).body(adminService.createAdmin(loginUser, dto));
    }

    // 34. 관리자 정보 조회 (같은 지점만)
    @GetMapping("/get_admin")
    public AdminDto getAdmin(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("adminId") Long adminId) {
        return adminService.getAdmin(loginUser, adminId);
    }

    // 35. 관리자 정보 수정 (본인만)
    @PatchMapping("/patch_admin")
    public AdminDto patchAdmin(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("adminId") Long adminId,
            @RequestBody AdminDto dto) {
        return adminService.updateAdmin(loginUser, adminId, dto);
    }

    // 36. 관리자 삭제 (같은 지점만, 본인 불가 / 성공 시 204)
    @DeleteMapping("/delete_admin")
    public ResponseEntity<Void> deleteAdmin(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("adminId") Long adminId) {
        adminService.deleteAdmin(loginUser, adminId);
        return ResponseEntity.noContent().build();
    }

}