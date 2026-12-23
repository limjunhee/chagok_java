package com.example.chagok.branch.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.branch.model.dto.BranchDto;
import com.example.chagok.branch.service.BranchService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.chagok.config.jwt.LoginUser;

// 지점 관련 HTTP 요청을 받아 서비스에 전달
@RestController
@RequiredArgsConstructor
public class BranchController {

    private final BranchService branchService;

    // 1. 새 지점 추가
    @PostMapping("/post_branch")
    public ResponseEntity<BranchDto> postBranch(@RequestBody BranchDto dto) {
        return ResponseEntity.status(HttpStatus.CREATED).body(branchService.createBranch(dto));
    }

    // 2. 지점 불러오기
    @GetMapping("/get_branch")
    public BranchDto getBranch(@RequestParam("branchId") Long branchId) {
        return branchService.getBranch(branchId);
    }

    // 3. 지점 정보 수정
    @PatchMapping("/patch_branch")
    public BranchDto patchBranch(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("branchId") Long branchId, @RequestBody BranchDto dto) {
        return branchService.updateBranch(loginUser, branchId, dto);
    }

    // 4. 지점 삭제 (성공 시 204)
    @DeleteMapping("/delete_branch")
    public ResponseEntity<Void> deleteBranch(@RequestParam("branchId") Long branchId) {
        branchService.deleteBranch(branchId);
        return ResponseEntity.noContent().build();
    }
}
