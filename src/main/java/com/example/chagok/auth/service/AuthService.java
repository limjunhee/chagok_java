package com.example.chagok.auth.service;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.auth.dto.LoginRequest;
import com.example.chagok.auth.dto.LoginResponse;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;


import lombok.RequiredArgsConstructor;

@Service 
@RequiredArgsConstructor 
@Transactional( readOnly = true )
public class AuthService {
    // 아이디 or 비번 다를 때 메시지(어느 쪽이 틀렸는지 알려주지 않기)
    private static final String LOGIN_FAIL = "아이디 또는 비밀번호가 올바르지 않습니다.";

    private final MemberRepository memberRepository;
    private final AdminRepository adminRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;

    // 회원 로그인
    public LoginResponse loginMember(LoginRequest request){
        validate(request);

        // loginId 대조(입력된 아이디가 DB에 있는 아이디인가)
        MemberEntity member = memberRepository.findByLoginId(request.loginId())
                              .orElseThrow(()-> new ResponseStatusException(HttpStatus.UNAUTHORIZED, LOGIN_FAIL));

        // 비밀번호 대조
        if (!passwordEncoder.matches(request.password(), member.getPassword())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, LOGIN_FAIL);
        }

        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "로그인할 수 없는 계정 상태입니다.");
        }

        String role = LoginUser.ROLE_MEMBER; // NORMAL·VIP 모두 같은 역할
        return new LoginResponse(createToken(member.getMemberId(), role), role, member.getMemberId());
    }

    // 관리자 로그인(status 검사 X)
    public LoginResponse loginAdmin(LoginRequest request){
        validate(request);

        // loginId 대조(입력된 아이디가 DB에 있는 아이디인가)
        AdminEntity admin = adminRepository.findByLoginId(request.loginId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, LOGIN_FAIL));

        // 비밀번호 대조
        if (!passwordEncoder.matches(request.password(), admin.getPassword())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, LOGIN_FAIL);
        }

        String role = LoginUser.ROLE_ADMIN;
        return new LoginResponse(createToken(admin.getAdminId(), role), role, admin.getAdminId());
    }

    // 토큰 발급
    private String createToken(Long id, String role) {
        return jwtProvider.createToken(id, role);
    }

    // loginId, password가 비어 있으면 400
    private void validate(LoginRequest request) {
        if (request == null || isBlank(request.loginId()) || isBlank(request.password())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "loginId, password가 필요합니다.");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
    
}
