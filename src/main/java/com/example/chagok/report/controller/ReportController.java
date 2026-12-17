package com.example.chagok.report.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyStatsDto;
import com.example.chagok.report.service.WeeklyStatsService;

import lombok.RequiredArgsConstructor;

// AI 주간 리포트
@RestController
@RequiredArgsConstructor
public class ReportController {

    private final WeeklyStatsService weeklyStatsService;

    // 리포트에 쓸 이번 주 숫자 (관리자의 담당 지점만)
    @GetMapping("/get_weeklyStats")
    public WeeklyStatsDto getWeeklyStats(@AuthenticationPrincipal LoginUser loginUser) {
        return weeklyStatsService.getWeeklyStats(loginUser);
    }
}