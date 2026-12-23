package com.example.chagok.config.jwt;

import java.time.Instant;
import java.util.Date;
import java.util.Set;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;

@Component
public class JwtProvider {
    // 허용 역할 정의 (사용자,관리자)
    private static final Set<String> ALLOWED_ROLES =
            Set.of(LoginUser.ROLE_MEMBER, LoginUser.ROLE_ADMIN);

    private final SecretKey secretKey;
    private final JwtParser jwtParser;
    private final long expirationMs;

    // 서명 키와 유효시간을 사용
    public JwtProvider(
            @Value("${jwt.secret}") String secret,
            @Value("${jwt.expiration-ms}") long expirationMs) {

        if (expirationMs <= 0) {
            throw new IllegalArgumentException(
                    "유효시간 오류");
        }
        this.secretKey = Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
        this.expirationMs = expirationMs;
        this.jwtParser = Jwts.parser()
                .verifyWith(secretKey)
                .require("tokenType", "ACCESS")
                .build();
    }

    // 로그인 성공 시 Access Token 생성
    public String createToken(Long id, String role) {
        // 입력값 검사
        if (id == null || id <= 0 || role == null || !ALLOWED_ROLES.contains(role)) {
            throw new IllegalArgumentException("사용자 ID 또는 권한이 올바르지 않습니다.");
        }

        Instant now = Instant.now();
        return Jwts.builder()
                .subject(id.toString())
                .claim("role", role)
                .claim("tokenType", "ACCESS")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusMillis(expirationMs)))
                .signWith(secretKey, Jwts.SIG.HS256)
                .compact();
    }

    // 토큰을 한 번 검증하고 사용자 ID와 역할을 함께 반환합니다.
    public LoginUser getLoginUser(String token) {
        Claims claims = parseClaims(token);
        return new LoginUser(
                Long.valueOf(claims.getSubject()),
                claims.get("role", String.class));
    }

    // 검증된 토큰에서 사용자 ID 조회
    public Long getId(String token) {
        return Long.valueOf(parseClaims(token).getSubject());
    }
    // 검증된 토큰에서 권한 조회
    public String getRole(String token) {
        return parseClaims(token).get("role", String.class);
    }

    // 서명과 만료를 검증하고 ID·권한·토큰 유형을 확인
    private Claims parseClaims(String token) {

        Claims claims = jwtParser
                .parseSignedClaims(token)
                .getPayload();

        Long id = Long.valueOf(claims.getSubject());
        String role = claims.get("role", String.class);

        if (id <= 0
                || role == null
                || !ALLOWED_ROLES.contains(role)
                || claims.getExpiration() == null) {
            throw new IllegalArgumentException(
                    "사용자 정보가 올바르지 않습니다.");
        }

        return claims;
    }

    // 서명, 만료 시각, 사용자 정보를 검증
    public boolean validateToken(String token) {
        try { 
            parseClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException exception) {
            return false;
        }
    }

}