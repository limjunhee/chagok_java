package com.example.chagok.config.jwt;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Cookie;

// 요청에 담긴 JWT를 검사하고 인증 정보를 등록
public class JwtFilter extends OncePerRequestFilter {

    // 공개 경로
    private static final Set<String> PUBLIC_POST_PATHS = Set.of(
            "/login_member", "/login_admin", "/post_member", "/logout_admin");

    private final JwtProvider jwtProvider;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final RequestMatcher bearerOnlyRequests;

    public JwtFilter(
            JwtProvider jwtProvider,
            AuthenticationEntryPoint authenticationEntryPoint,
            RequestMatcher bearerOnlyRequests) {

        this.jwtProvider = jwtProvider;
        this.authenticationEntryPoint = authenticationEntryPoint;
        this.bearerOnlyRequests = bearerOnlyRequests;
    }

    // 로그인·회원가입은 만료되거나 잘못된 토큰이 붙어도 처리합니다.
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI()
                .substring(request.getContextPath().length());
        return "POST".equals(request.getMethod())
                && PUBLIC_POST_PATHS.contains(path);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {

        // 1. Authorization 헤더와 쿠키 읽기(앱은 헤더, 관리자 웹은 쿠키)
        String authorization =
                request.getHeader(HttpHeaders.AUTHORIZATION);
        Cookie cookie = bearerOnlyRequests.matches(request) ? null : WebUtils.getCookie(request, AuthCookie.NAME);

        // 2. 둘 다 없으면 다음 필터에서 접근 권한을 판단 (토큰 없어도 로그인, 회원가입, 로그아웃은 가능)
        if (authorization == null && cookie == null) {
            filterChain.doFilter(request, response);
            return;
        }
        // 토큰 사용자 확인, 사용자 등록
        try {
            // 3~4. 토큰 문자열 꺼내기 (헤더가 있으면 헤더 먼저)
            String token = authorization != null
                ? getBearerToken(authorization)
                : cookie.getValue();

            // 5. 토큰을 한 번 검증하고 로그인 사용자 정보를 가져옵니다.
            LoginUser loginUser = jwtProvider.getLoginUser(token);

            // 6. Spring Security가 사용할 인증정보를 생성
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            loginUser,
                            null,
                            List.of(new SimpleGrantedAuthority(loginUser.role())));

            // 7. 현재 요청의 인증 정보로 등록
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);

        } catch (JwtException
                | IllegalArgumentException
                | AuthenticationException exception) {

            SecurityContextHolder.clearContext();

            // JWT 검증 실패를 공통 401 응답으로 처리합니다.
            authenticationEntryPoint.commence(
                    request, response,
                    new BadCredentialsException(
                            "유효하지 않은 인증 정보입니다.", exception));
            return;
        }



        // 8. 인증 정보 등록 후 다음 필터로 전달합니다.
        filterChain.doFilter(request, response);
    }

    // Bearer 형식을 확인하고 뒤에 있는 토큰만 꺼냅니다.
    private String getBearerToken(String authorization) {
            if (!authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
                    throw new BadCredentialsException(
                                    "Bearer 인증 형식이 필요합니다.");
            }
            return authorization.substring(7).trim();
    }
}
