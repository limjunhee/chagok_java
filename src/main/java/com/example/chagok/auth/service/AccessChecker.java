package com.example.chagok.auth.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

// 서비스에서 공통으로 쓰는 권한 검사 (본인 확인, 지점 검사)
// URL 권한(SecurityConfig)은 "로그인했는지, 관리자인지"까지만 보므로
// "본인 것인지, 자기 지점 것인지"는 각 서비스에서 이 클래스로 검사
@Component
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AccessChecker {

    private final AdminRepository adminRepository;

    // 로그인 여부 확인 (토큰이 없으면 LoginUser가 null로 들어옴)
    public void requireLogin(LoginUser loginUser) {
        if (loginUser == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }
    }

    // 회원 본인 확인 (조회용)
    // 회원: 자기 memberId만 통과
    // 관리자: DB에 존재하는 계정인지 확인한 뒤 통과
    public void checkOwner(LoginUser loginUser, Long memberId) {
        requireLogin(loginUser);
        if (loginUser.isAdmin()) {
            findAdmin(loginUser); // 삭제된 관리자 토큰이면 401
            return;
        }
        if (!loginUser.isMember() || !loginUser.id().equals(memberId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인 정보만 접근할 수 있습니다.");
        }
    }

    // 회원 본인만 허용(관리자도 통과 불가)
    // 정보 수정·삭제 등 본인만 해야 하는 작업에서 사용
    // patch_member, delete_member
    public void checkSelf(LoginUser loginUser, Long memberId) {
        requireLogin(loginUser);
        if (!loginUser.isMember() || !loginUser.id().equals(memberId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인 정보만 변경할 수 있습니다.");
        }
    }

    // 관리자 지점 확인 (지점별 관리자는 자기 지점 데이터만 다룰 수 있음)
    // 토큰에 branchId를 넣지 않고 매번 DB에서 조회 → 지점이 바뀌거나 삭제된 관리자도 바로 반영
    public void checkAdminBranch(LoginUser loginUser, Long branchId) {
        AdminEntity admin = findAdmin(loginUser);
        if (!admin.getBranch().getBranchId().equals(branchId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "담당 지점의 데이터만 다룰 수 있습니다.");
        }
    }

    // 로그인한 관리자를 DB에서 조회 (관리자가 아니면 403, 삭제된 관리자면 401)
    public AdminEntity findAdmin(LoginUser loginUser) {
        requireLogin(loginUser);
        if (!loginUser.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "관리자만 접근할 수 있습니다.");
        }
        return adminRepository.findById(loginUser.id())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "존재하지 않는 관리자입니다."));
    }
}