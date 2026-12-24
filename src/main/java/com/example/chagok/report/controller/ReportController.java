package com.example.chagok.report.controller;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.report.model.dto.ReportMailSettingDto;
import com.example.chagok.report.service.ReportMailSettingService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyStatsDto;
import com.example.chagok.report.service.WeeklyStatsService;
import com.example.chagok.report.model.dto.WeeklyChartDto;
import com.example.chagok.report.model.dto.WeeklyReportDto;
import com.example.chagok.report.service.WeeklyChartService;
import com.example.chagok.report.service.WeeklyReportService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.RequestParam;


// AI 주간 리포트
@RestController
@RequiredArgsConstructor
public class ReportController {

    private final WeeklyStatsService weeklyStatsService;
    private final WeeklyReportService weeklyReportService;
    private final WeeklyChartService weeklyChartService;
    private final ReportMailSettingService reportMailSettingService;

    // 리포트에 쓸 이번 주 숫자 (관리자의 담당 지점만)
    @GetMapping("/get_weeklyStats")
    public WeeklyStatsDto getWeeklyStats(@AuthenticationPrincipal LoginUser loginUser) {
        return weeklyStatsService.getWeeklyStats(loginUser);
    }

    // 숫자 + AI 요약(관리자의 담당 지점만). week를 안 보내면 이번 주
    @GetMapping("/get_weeklyReport")
    public WeeklyReportDto getWeeklyReport(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(value = "week", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @RequestParam(value = "refresh", defaultValue = "false") boolean refresh) {
        return weeklyReportService.getWeeklyReport(loginUser, week, refresh);
    }

    // PDF 보고서의 그래프용 집계 (끝난 주만). 예: /get_weeklyCharts?week=2026-12-14
    @GetMapping("/get_weeklyCharts")
    public WeeklyChartDto getWeeklyCharts(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week) {
        return weeklyChartService.getWeeklyCharts(loginUser, week);
    }

        // 주간 보고서 메일 설정 조회 (로그인한 관리자 본인)
    @GetMapping("/get_reportMailSetting")
    public ReportMailSettingDto getReportMailSetting(@AuthenticationPrincipal LoginUser loginUser) {
        return reportMailSettingService.getSetting(loginUser);
    }

    // 주간 보고서 메일 설정 저장 (받을 이메일, 자동 전송 켜기/끄기)
    @PatchMapping("/patch_reportMailSetting")
    public ReportMailSettingDto patchReportMailSetting(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody ReportMailSettingDto dto) {
        return reportMailSettingService.updateSetting(loginUser, dto);
    }
}