package com.example.chagok.config;

import jakarta.servlet.DispatcherType; // 요청 처리 종류 (REQUEST, ASYNC, ERROR)

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.example.chagok.config.error.ApiErrorResponse;
import com.example.chagok.config.jwt.JwtFilter;
import com.example.chagok.config.jwt.JwtProvider;

import tools.jackson.databind.json.JsonMapper;

@Configuration
public class SecurityConfig {

    // 회원가입·관리자 생성·로그인에서 사용하는 비밀번호 처리 빈.
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // 인증 실패 시 공통 401 응답을 반환
    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint(
            JsonMapper jsonMapper) {

        return (request, response, exception) -> {

            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader(
                    HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer");

            ApiErrorResponse body = new ApiErrorResponse(
                    401,
                    "UNAUTHORIZED",
                    "로그인 필요",
                    request.getRequestURI());

            jsonMapper.writeValue(response.getWriter(), body);
        };
    }

    // 권한 부족 시 공통 403 응답을 반환
    @Bean
    public AccessDeniedHandler accessDeniedHandler(
            JsonMapper jsonMapper) {

        return (request, response, exception) -> {

            response.setStatus(HttpStatus.FORBIDDEN.value());
            response.setContentType("application/json;charset=UTF-8");

            ApiErrorResponse body = new ApiErrorResponse(
                    403,
                    "FORBIDDEN",
                    "권한이 없습니다.",
                    request.getRequestURI());

            jsonMapper.writeValue(response.getWriter(), body);
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtProvider jwtProvider,
            AuthenticationEntryPoint authenticationEntryPoint,
            AccessDeniedHandler accessDeniedHandler)
            throws Exception {

        PathPatternRequestMatcher memberPushRequests = PathPatternRequestMatcher.withDefaults()
                .matcher("/api/me/push-installations/**");
        JwtFilter jwtFilter = new JwtFilter(jwtProvider, authenticationEntryPoint, memberPushRequests);

        http
                // CORS 설정 적용
                .cors(Customizer.withDefaults())

                // CSRF 토큰 대신 쿠키 SameSite 속성 + CORS의 Origin 검사로 막음
                .csrf(AbstractHttpConfigurer::disable)

                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)

                // 요청마다 JWT로 인증. Stateless
                .sessionManagement(session -> session
                        .sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS))

                // 모든 주소경로별 접근 권한을 설정
                .authorizeHttpRequests(auth -> auth

                        // [SSE] 연결이 끝날 때 서버 내부에서 한 번 더 도는 처리(ASYNC)와 오류 처리(ERROR)는 허용
                        // - 이때는 JwtFilter가 다시 안 돌아서 로그인 정보가 없음 → 막으면 AccessDenied 오류 로그
                        // - 브라우저가 직접 보낼 수 없고, 이미 인증을 통과한 요청이라 안전
                        // - 위에서부터 먼저 맞는 규칙이 적용되므로 맨 앞에 둠
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
                        .permitAll()

                        .requestMatchers(HttpMethod.OPTIONS, "/**")
                        .permitAll()

                        .requestMatchers("/error")
                        .permitAll()

                        .requestMatchers(HttpMethod.POST, // 로그인,회원가입, 로그아웃만 토큰없이 가능
                            "/login_member",
                                        "/login_admin",
                                        "/logout_admin",
                                        "/post_member")
                        .permitAll()

                        // 테스트 쿠폰 이벤트: 관리자는 운영, 회원은 참여
                        .requestMatchers("/api/admin/event", "/api/admin/event/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-analysis/v2", "/api/admin/wook-analysis/v2/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-live-analysis/v1", "/api/admin/wook-live-analysis/v1/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-live-parking/v1", "/api/admin/wook-live-parking/v1/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-parking-only", "/api/admin/wook-parking-only/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-push-test", "/api/admin/wook-push-test/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-notices", "/api/admin/wook-notices/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-parking", "/api/admin/wook-parking/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/admin/wook-exit/v1", "/api/admin/wook-exit/v1/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/event", "/api/event/**")
                        .hasRole("MEMBER")
                        // 지점 생성·삭제는 샘플 SQL로 관리합니다.
                        .requestMatchers("/post_branch", "/delete_branch")
                        .denyAll()

                        // 회원 챗봇 (질문·보관함·대화방 조회/삭제). 아래 관리자용 "/chatbot/**" 보다 먼저 둔다.
                        .requestMatchers("/chatbot/user", "/chatbot/user/**")
                        .hasRole("MEMBER")
                        .requestMatchers(memberPushRequests)
                        .hasRole("MEMBER")

                        .requestMatchers(HttpMethod.POST, "/api/admin/push/test")
                        .hasRole("ADMIN")

                        // 기기 UUID와 회원 번호가 있는 로컬 테스트 목록도 관리자에게만 공개합니다.
                        .requestMatchers(HttpMethod.GET, "/api/admin/push/test/targets")
                        .hasRole("ADMIN")

                        .requestMatchers(
                                "/patch_branch",

                                "/patch_memberStatus",

                                "/get_registerAll",
                                "/get_registerPendingCount",
                                "/patch_registerStatus",
                                "/delete_register",

                                // 관리자 AI 챗봇 중계 (대화·확인 실행·기록 삭제)
                                "/chatbot/**",

                                "/post_admin",
                                "/get_admin",
                                "/patch_admin",
                                "/delete_admin",

                                "/post_floor",
                                "/patch_floor",
                                "/active_floor",

                                "/post_zone",
                                "/patch_zone",
                                "/active_zone",

                                "/post_seats",
                                "/patch_seats",
                                "/active_seats",

                                "/api/plate/entry",
                                "/api/plate/exit",
                                "/api/plate/entry/recognize",
                                "/api/plate/exit/recognize",
                                "/api/plate/entry/save",
                                "/api/plate/exit/save",
                                "/api/plate/entry/stream",
                                "/api/plate/exit/stream",
                                "/api/vehicle-match/analyze",
                                "/api/vehicle-match/analyze/stream",
                                "/api/vehicle-match/*/scan",
                                "/api/vehicle-match/*/parking",
                                "/post_record",
                                "/get_violationRecords",
                                "/patch_record",

                                "/get_paymentAll",
                                "/post_paymentCancel")
                        .hasRole("ADMIN")   // 관리자 권한
                        .anyRequest().authenticated()) // 그 외 API

                // 인증 실패·권한 부족 응답을 연결합니다.
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(
                                authenticationEntryPoint)
                        .accessDeniedHandler(
                                accessDeniedHandler))

                // 권한 검사 전에 JWT 인증을 수행하도록 등록합니다.
                .addFilterBefore(
                        jwtFilter,
                        UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    // 설정된 웹 주소와, 로컬 개발 옵션이 켜져 있으면 localhost의 임의 포트를 허용합니다.
    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origin:http://localhost:5173}")
            String allowedOrigin,
            @Value("${app.cors.allow-localhost:false}")
            boolean allowLocalhost) {

        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(
                List.of(allowedOrigin));

        if (allowLocalhost) {
            configuration.setAllowedOriginPatterns(
                    List.of(
                            "http://localhost:[*]",
                            "http://127.0.0.1:[*]"));
        }

        configuration.setAllowedMethods(
                List.of(
                        "GET",
                        "HEAD",
                        "POST",
                        "PUT",
                        "PATCH",
                        "DELETE",
                        "OPTIONS"));

        configuration.setAllowedHeaders(
                List.of(
                        "Authorization",
                        "Content-Type",
                        "Range"));

        configuration.setExposedHeaders(
                List.of(
                        "Accept-Ranges",
                        "Content-Range",
                        "Content-Length",
                        "Content-Disposition"));

        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration(
                "/**",
                configuration);

        return source;
    }
}
