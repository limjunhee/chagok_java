package com.example.chagok.auth.dto;

// 로그인 응답 레코드 객체(회원, 관리자 공통)
// 예: { "token": "eyJhbGciOi...", "role": "ROLE_MEMBER", "id": 2 }
// id: 회원이면 memberId, 관리자면 adminId
public record LoginResponse(String token, String role, Long id) {
    
}
