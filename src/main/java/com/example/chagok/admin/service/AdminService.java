package com.example.chagok.admin.service;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.dto.AdminDto;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

// 관리자 등록·조회·수정·삭제 로직
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminService {

    private final AdminRepository adminRepository;
    private final AccessChecker accessChecker;
    private final PasswordEncoder passwordEncoder;

    // 33. 관리자 추가 (자기 지점에만 추가 가능, branchId를 안 보내면 자기 지점)
    @Transactional
    public AdminDto createAdmin(LoginUser loginUser, AdminDto dto) {
        AdminEntity me = accessChecker.findAdmin(loginUser);
        if (dto.getBranchId() != null && !dto.getBranchId().equals(me.getBranch().getBranchId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "담당 지점의 관리자만 추가할 수 있습니다.");
        }
        checkText(dto.getLoginId(), 50, "loginId");
        checkText(dto.getPassword(), 255, "password");
        checkText(dto.getName(), 20, "name");
        if (adminRepository.existsByLoginId(dto.getLoginId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.");
        }
        dto.setAdminId(null); // 새로 만드는 것이므로 id는 DB가 정함
        dto.setPassword(passwordEncoder.encode(dto.getPassword())); // 평문 → BCrypt
        return AdminDto.entityToDto(adminRepository.save(dto.dtoToEntity(me.getBranch())));
    }

    // 34. 관리자 정보 조회 (같은 지점 관리자만)
    public AdminDto getAdmin(LoginUser loginUser, Long adminId) {
        AdminEntity target = findAdmin(adminId);
        accessChecker.checkAdminBranch(loginUser, target.getBranch().getBranchId());
        return AdminDto.entityToDto(target);
    }

    // 35. 관리자 정보 수정 (본인만, 아이디·비밀번호·이름, 보낸 값만 수정 / 담당 지점은 변경 불가)
    @Transactional
    public AdminDto updateAdmin(LoginUser loginUser, Long adminId, AdminDto dto) {
        AdminEntity me = accessChecker.findAdmin(loginUser);
        if (!me.getAdminId().equals(adminId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인 계정만 수정할 수 있습니다.");
        }
        if (dto.getBranchId() != null && !dto.getBranchId().equals(me.getBranch().getBranchId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "담당 지점은 변경할 수 없습니다.");
        }

        if (dto.getLoginId() != null && !dto.getLoginId().equals(me.getLoginId())) {
            checkText(dto.getLoginId(), 50, "loginId");
            if (adminRepository.existsByLoginId(dto.getLoginId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.");
            }
            me.setLoginId(dto.getLoginId());
        }
        if (dto.getPassword() != null) {
            checkText(dto.getPassword(), 255, "password");
            me.setPassword(passwordEncoder.encode(dto.getPassword()));
        }
        if (dto.getName() != null) {
            checkText(dto.getName(), 20, "name");
            me.setName(dto.getName());
        }

        return AdminDto.entityToDto(adminRepository.saveAndFlush(me));
    }

    // 36. 관리자 삭제 (같은 지점 관리자만, 본인 계정은 삭제 불가)
    @Transactional
    public void deleteAdmin(LoginUser loginUser, Long adminId) {
        AdminEntity me = accessChecker.findAdmin(loginUser);
        if (me.getAdminId().equals(adminId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "본인 계정은 삭제할 수 없습니다.");
        }
        AdminEntity target = findAdmin(adminId);
        if (!target.getBranch().getBranchId().equals(me.getBranch().getBranchId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "담당 지점의 관리자만 삭제할 수 있습니다.");
        }
        adminRepository.delete(target);
    }

    // 관리자를 찾고, 없으면 404
    private AdminEntity findAdmin(Long adminId) {
        if (adminId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "adminId가 필요합니다.");
        }
        return adminRepository.findById(adminId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "관리자를 찾을 수 없습니다."));
    }

    // 필수 문자열: 비어 있거나 너무 길면 400
    private void checkText(String value, int maxLength, String field) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 값이 필요합니다.");
        }
        if (value.length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + "은(는) " + maxLength + "자 이하여야 합니다.");
        }
    }


    ///////////////////// ======================================================/////////////////////////////////////////////////

    @GetMapping("/wook")
    public int wook(int number){
        wook(number);
        return 4;
    }




    ///////////////////// ======================================================/////////////////////////////////////////////////


}

// [관리자는 Member와 다르게 요청 DTO를 나누지 않는 이유]
// AdminDto에는 status, grade와 같은 권한 관련 필드가 없기 때문
// adminId, branchId는 중요하나 두 필드를 이 서비스에서 명시적으로 처리한다.

// adminId -> setAdminId(null)로 지운다
// branchID -> 다른 지점을 건드리려고 한다면 400/403을 낸다.

// 나중에 AdminDto에 권한 관련 필드가 생긴다면 그때 Member처럼 요청 DTO를 나눠보자.
