package com.example.chagok.report.service;

import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.ReportMailSettingDto;

import lombok.RequiredArgsConstructor;

// 주간 보고서를 받을 이메일과 자동 전송 여부 (로그인한 관리자 본인 것만)
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReportMailSettingService {

    private static final int MAX_EMAIL_LENGTH = 100; // admin.report_email 칸 길이
    private static final Pattern EMAIL = Pattern.compile("[^@\\s,;]+@[^@\\s,;]+\\.[^@\\s,;.]+"); // 이름@주소.끝

    private final AccessChecker accessChecker;

    public ReportMailSettingDto getSetting(LoginUser loginUser) {
        return toDto(accessChecker.findAdmin(loginUser)); // 회원이면 403
    }

    @Transactional
    public ReportMailSettingDto updateSetting(LoginUser loginUser, ReportMailSettingDto dto) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);

        // 빈칸으로 보내면 이메일을 지운다
        String email = (dto.email() == null || dto.email().isBlank()) ? null : dto.email().trim();
        if (email != null && (email.length() > MAX_EMAIL_LENGTH || !EMAIL.matcher(email).matches())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이메일 형식이 올바르지 않습니다.");
        }
        if (dto.enabled() && email == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "자동 전송을 켜려면 이메일을 먼저 입력해 주세요.");
        }

        admin.setReportEmail(email);
        admin.setReportMailEnabled(dto.enabled()); // 트랜잭션이 끝날 때 저장된다
        return toDto(admin);
    }

    private ReportMailSettingDto toDto(AdminEntity admin) {
        return new ReportMailSettingDto(admin.getReportEmail(), admin.isReportMailEnabled());
    }
}