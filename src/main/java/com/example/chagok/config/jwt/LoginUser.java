package com.example.chagok.config.jwt;

// JWT 필터가 토큰에서 꺼낸 로그인 사용자 정보
// 컨트롤러에서 @AuthenticationPrincipal LoginUser loginUser 로 받아서 사용
// id: 회원이면 memberId, 관리자면 adminId
public record LoginUser(Long id, String role) {

    // 역할 문자열은 여기 한곳에서만 정의 (A의 JwtProvider·필터, B의 AuthService가 같이 사용)
    public static final String ROLE_MEMBER = "ROLE_MEMBER";
    public static final String ROLE_ADMIN = "ROLE_ADMIN";

    public boolean isMember() {
        return ROLE_MEMBER.equals(role);
    }

    public boolean isAdmin() {
        return ROLE_ADMIN.equals(role);
    }
}
