package com.example.chagok.config.jwt;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;


// 관리자 웹 로그인 토큰을 담는 HttpOnly 쿠키를 만드는 클래스
@Component
public class AuthCookie {
    
    // JwtFilter로 로그인 토큰을 검사하기 위해 같은 이름을 매핑
    public static final String NAME = "access_token";

    private final long expirationMs;
    private final boolean secure;
    private final String sameSite;

    public AuthCookie(
        @Value("${jwt.expiration-ms}") long expirationMs,
        @Value("${app.auth-cookie.secure:false}") boolean secure,
        @Value("${app.auth-cookie.same-site:Lax}") String sameSite){
            
        this.expirationMs = expirationMs;
        this.secure = secure;
        this.sameSite = sameSite;
    }

    // 로그인 : 토큰과 같은 시간 동안만 유지되는 쿠키
    public ResponseCookie create(String token) {
        return build(token, Duration.ofMillis(expirationMs));
    }

    // 로그아웃 : 유효시간 0 -> 브라우저가 바로 삭제함
    public ResponseCookie delete(){
        return build("", Duration.ZERO);
    }

    private ResponseCookie build(String value, Duration maxAge){
        return ResponseCookie.from(NAME, value)
                .httpOnly(true) // js가 쿠키를 읽을 수 없음
                .secure(secure)          // true면 HTTPS에서만 전송 (개발 중엔 false)
                .sameSite(sameSite)      // 다른 사이트에서 보낸 Post, Patch, Delete에는 쿠키를 안 붙임
                .path("/")          // 모든 API 주소에 쿠키 보냄
                .maxAge(maxAge)
                .build();
    }
}
