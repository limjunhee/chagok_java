package com.example.chagok.auth.controller;

import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.auth.dto.LoginRequest;
import com.example.chagok.auth.dto.LoginResponse;
import com.example.chagok.auth.service.AuthService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.config.jwt.AuthCookie;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;


@RestController 
@RequiredArgsConstructor 
public class AuthController {
    private final AuthService authService;
    private final AuthCookie authCookie;
    
    // 회원 로그인(성공 시 200 + 토큰 생성)
    @PostMapping("/login_member")
    public LoginResponse loginMember(@RequestBody LoginRequest request) {
        return authService.loginMember(request);
    }
    
    // 관리자 로그인(성공 시 200 + 토큰을 HttpOnly 쿠키로도 전달)
    @PostMapping("/login_admin")
    public ResponseEntity<LoginUser> loginAdmin(@RequestBody LoginRequest request) {
        LoginResponse login = authService.loginAdmin(request);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, authCookie.create(login.token()).toString())
                .body(new LoginUser(login.id(), login.role()));
    }

    // 관리자 로그아웃(쿠키 삭제, 성공 시 204)
    @PostMapping("/logout_admin")
    public ResponseEntity<Void> logoutAdmin() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, authCookie.delete().toString())
                .build();
    }
    
    // JWT로 인증된 사용자의 ID와 역할을 확인
    @GetMapping("/auth/user")
    public LoginUser getUser(
            @AuthenticationPrincipal LoginUser loginUser) {

        return loginUser;
    }
}
