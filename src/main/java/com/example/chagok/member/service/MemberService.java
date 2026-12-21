package com.example.chagok.member.service;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.register.repository.RegisterRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.dto.MemberDto;
import com.example.chagok.member.model.dto.MemberSignupRequest;
import com.example.chagok.member.model.dto.MemberStatusRequest;
import com.example.chagok.member.model.dto.MemberUpdateRequest;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.service.MemberPushInstallationService;

import lombok.RequiredArgsConstructor;

// 회원가입·조회·수정·탈퇴 로직 (로그인은 auth/service/AuthService)
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MemberService {

    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessChecker accessChecker;
    private final RegisterRepository registerRepository;
    private final MemberPushInstallationService memberPushInstallationService;

    // 25. 회원 추가(회원가입)
    @Transactional
    public MemberDto createMember(MemberSignupRequest request) {

        // 아이디, 비밀번호, 사용자 이름, 전화번호에 대한 입력 여부와 최대 길이 초과 여부를 확인
        // 하단의 checkText 함수 참고
        checkText(request.loginId(), 50, "loginId");
        checkText(request.password(), 255, "password");
        checkText(request.name(), 30, "name");
        checkLength(request.phone(), 20, "phone");

        // 아이디 중복 여부 확인
        if (memberRepository.existsByLoginId(request.loginId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.");
        }

        // dto 빌더 패턴 생성
        MemberDto dto = MemberDto.builder()
                                .loginId(request.loginId())
                                .password(passwordEncoder.encode(request.password())) // 평문 -> 암호문(Bcrypt)
                                .name(request.name())
                                .phone(request.phone())
                                .grade(MemberGrade.NORMAL) // 회원 등급 기본값: 일반
                                .status(MemberStatus.ACTIVE) // 회원 상태 기본값: 활성
                                .build();

        return MemberDto.entityToDto(memberRepository.save(dto.dtoToEntity()));
    }

    // 26. 회원정보 조회 (회원은 본인만, 관리자는 모든 회원 정보를 조회)
    public MemberDto getMember(LoginUser loginUser, Long memberId) {
        accessChecker.checkOwner(loginUser, memberId);
        return MemberDto.entityToDto(findMember(memberId));
    }

    // 회원 목록 조회 (관리자 전용, 회원 번호 순)
    public List<MemberDto> getMemberAll(LoginUser loginUser) {
        accessChecker.findAdmin(loginUser); // 관리자가 아니면 403, 삭제된 관리자면 401
        return memberRepository.findAll(Sort.by("memberId")).stream()
                .map(MemberDto::entityToDto)
                .toList();
    }

    // 27. 회원정보 수정 (보낸 값만 수정, 비밀번호는 암호화해서 저장)
    @Transactional
    public MemberDto updateMember(LoginUser loginUser, Long memberId, MemberUpdateRequest request) {
        accessChecker.checkSelf(loginUser, memberId);
        MemberEntity member = findMemberForUpdate(memberId);

        // 탈퇴 회원은 수정 불가 (updated_at이 바뀌면 30일 뒤 자동 삭제 기준이 다시 시작되므로)
        if (member.getStatus() == MemberStatus.WITHDRAWN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "탈퇴한 회원은 수정할 수 없습니다.");
        }

        // if - 아이디를 보냈고(Null X), 지금 아이디와 다를 때만 중복 검사 후 변경
        if (request.loginId() != null && !request.loginId().equals(member.getLoginId())) {
            checkText(request.loginId(), 50, "loginId");
            if (memberRepository.existsByLoginId(request.loginId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.");
            }
            member.setLoginId(request.loginId());
        }
        
        // password를 변경하기 위해 입력한 경우
        if (request.password() != null) {
            checkText(request.password(), 255, "password");
            member.setPassword(passwordEncoder.encode(request.password()));
        }

        // 이름을 변경하기 위해 입력한 경우
        if (request.name() != null) {
            checkText(request.name(), 30, "name");
            member.setName(request.name());
        }

        // 전화번호를 변경하기 위해 입력한 경우
        if (request.phone() != null) {
            checkLength(request.phone(), 20, "phone");
            member.setPhone(request.phone());
        }

        // 변경값 DTO를 리포지토리에 반환
        return MemberDto.entityToDto(memberRepository.saveAndFlush(member));
    }

    // 회원 등급·상태 변경 (관리자 전용)
    @Transactional
    public MemberDto updateGradeStatus(LoginUser loginUser, Long memberId, MemberStatusRequest request) {
        
        // 현재 접속한 사람이 관리자인지 판별
        accessChecker.findAdmin(loginUser); // 관리자가 아니면 403, 삭제된 관리자면 401

        if (request.grade() == null && request.status() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "grade 또는 status가 필요합니다.");
        }
        MemberEntity member = findMemberForUpdate(memberId);
        if (member.getStatus() == MemberStatus.WITHDRAWN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "탈퇴한 회원은 수정할 수 없습니다.");
        }
        if (request.grade() != null) member.setGrade(request.grade());
        if (request.status() != null) member.setStatus(request.status());
        if (request.status() == MemberStatus.WITHDRAWN) {
            memberPushInstallationService.removeMemberInstallations(memberId);
        }

        return MemberDto.entityToDto(memberRepository.saveAndFlush(member));
    }

    // 28. 회원 삭제(회원탈퇴)
    // 실제로 행을 지우지 않고 status를 WITHDRAWN으로 바꿈 (탈퇴 회원 기록·차량 등록 기록 보존)
    // 로그인은 ACTIVE 회원만 허용하므로 탈퇴 후에는 로그인할 수 없음
    @Transactional
    public void deleteMember(LoginUser loginUser, Long memberId) {
        // 본인이 본인 계정을 삭제하려는 게 맞는지 검증
        accessChecker.checkSelf(loginUser, memberId);
        MemberEntity member = findMemberForUpdate(memberId);
        member.setStatus(MemberStatus.WITHDRAWN); // 이미 탈퇴 상태여도 그대로 WITHDRAWN 유지
        memberPushInstallationService.removeMemberInstallations(memberId);
    }

    // 탈퇴 회원 실제 삭제 (스케줄러에서 호출)
    // 탈퇴(WITHDRAWN) 후 updated_at이 cutoff보다 이전인 회원 → 차량 등록(register) 먼저 삭제 → 회원 삭제
    // 주차기록은 회원이 아니라 차량을 가리키므로 그대로 남음
    @Transactional
    public int deleteWithdrawnMembers(LocalDateTime cutoff) {
        List<MemberEntity> targets = memberRepository.findAllByStatusAndUpdatedAtBefore(MemberStatus.WITHDRAWN, cutoff);
        for (MemberEntity member : targets) {
            memberPushInstallationService.removeMemberInstallations(member.getMemberId());
            registerRepository.deleteAll(registerRepository.findAllByMember_MemberId(member.getMemberId()));
        }
        memberRepository.deleteAll(targets);
        return targets.size();
    }
    
    // 회원을 찾고, 없으면 404
    private MemberEntity findMember(Long memberId) {
        if (memberId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "memberId가 필요합니다.");
        }
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    private MemberEntity findMemberForUpdate(Long memberId) {
        if (memberId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "memberId가 필요합니다.");
        }
        return memberRepository.findByMemberIdForUpdate(memberId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    // 필수 문자열: 비어 있거나 너무 길다면 400 반환
    private void checkText(String value, int maxLength, String field) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 값이 필요합니다.");
        }
        checkLength(value, maxLength, field);
    }

    // 선택 문자열: 값이 있을 때 길이만 검사 (DB 컬럼 길이와 맞춤)
    private void checkLength(String value, int maxLength, String field) {
        if (value != null && value.length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + "은(는) " + maxLength + "자 이하여야 합니다.");
        }
    }
}
