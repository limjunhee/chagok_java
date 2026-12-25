package com.example.chagok.report.scheduler;

import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.service.ReportMailService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 주간 보고서 자동 전송: 매주 월요일, 자동 전송을 켜 둔 관리자에게 지난주 보고서를 메일로 보냄
@Slf4j
@Component
@RequiredArgsConstructor
public class WeeklyReportMailScheduler {

    private final AdminRepository adminRepository;
    private final ReportMailService reportMailService;

    // 매주 월요일 오전 9시(한국 시간)에 실행 (초 분 시 일 월 요일)
    @Scheduled(cron = "${app.report.mail-cron:0 0 9 * * MON}", zone = "Asia/Seoul",
            scheduler = "reportMailScheduler")
    public void sendWeeklyReports() {
        List<AdminEntity> admins = adminRepository.findAllByReportMailEnabledTrue();
        int sent = 0;
        for (AdminEntity admin : admins) {
            try {
                reportMailService.sendLastWeek(new LoginUser(admin.getAdminId(), LoginUser.ROLE_ADMIN));
                sent++;
            } catch (RuntimeException e) { // 한 명이 실패해도 나머지 관리자에게는 계속 보냄
                log.warn("주간 보고서 자동 전송 실패 (adminId={}): {}", admin.getAdminId(), e.getMessage());
            }
        }
        log.info("주간 보고서 자동 전송 완료: {}명 중 {}명 성공", admins.size(), sent);
    }
}
