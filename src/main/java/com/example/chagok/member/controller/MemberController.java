package com.example.chagok.member.controller;

import java.util.List;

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

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.dto.MemberDto;
import com.example.chagok.member.model.dto.MemberSignupRequest;
import com.example.chagok.member.model.dto.MemberStatusRequest;
import com.example.chagok.member.model.dto.MemberUpdateRequest;
import com.example.chagok.member.service.MemberService;

import lombok.RequiredArgsConstructor;

// 회원 관련 HTTP 요청을 받아 서비스에 전달 (로그인은 auth/controller/AuthController)
@RestController
@RequiredArgsConstructor
public class MemberController {

    private final MemberService memberService;

    // 25. 회원 추가(회원가입)
    @PostMapping("/post_member")
    public ResponseEntity<MemberDto> postMember(@RequestBody MemberSignupRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(memberService.createMember(request));
    }

    // 26. 회원정보 조회
    @GetMapping("/get_member")
    public MemberDto getMember(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("memberId") Long memberId) {
        return memberService.getMember(loginUser, memberId);
    }

    // 회원 목록 조회 (관리자 전용)
    @GetMapping("/get_memberAll")
    public List<MemberDto> getMemberAll(@AuthenticationPrincipal LoginUser loginUser) {
        return memberService.getMemberAll(loginUser);
    }
    
    // 27. 회원정보 수정 (본인)
    @PatchMapping("/patch_member")
    public MemberDto patchMember(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("memberId") Long memberId,
            @RequestBody MemberUpdateRequest request) {
        return memberService.updateMember(loginUser, memberId, request);
    }

    // 회원 등급·상태 변경 (관리자 전용)
    @PatchMapping("/patch_memberStatus")
    public MemberDto patchMemberStatus(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("memberId") Long memberId,
            @RequestBody MemberStatusRequest request) {
        return memberService.updateGradeStatus(loginUser, memberId, request);
    }

    // 28. 회원 삭제(회원탈퇴): status를 WITHDRAWN으로 변경 (성공 시 204)
    @DeleteMapping("/delete_member")
    public ResponseEntity<Void> deleteMember(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("memberId") Long memberId) {
        memberService.deleteMember(loginUser, memberId);
        return ResponseEntity.noContent().build();
    }
}