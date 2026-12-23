package com.example.chagok.dashboard.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.dashboard.model.dto.DashboardDto;
import com.example.chagok.dashboard.service.DashboardService;

import com.example.chagok.dashboard.model.dto.SpecialSeatDto;

import lombok.RequiredArgsConstructor;

// 관리자 대시보드 현황
@RestController
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    // 예: /get_dashboard?period=7d (period: today·7d·30d, 기본 today)
    @GetMapping("/get_dashboard")
    public DashboardDto getDashboard(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(value = "period", required = false) String period) {
        return dashboardService.getDashboard(loginUser, period);
    }

    // 현 지점의 전용 주차면(VIP·장애인·EV) 목록 조회
    @GetMapping("/get_specialSeats")
    public SpecialSeatDto getSpecialSeats(@AuthenticationPrincipal LoginUser loginUser) {
        return dashboardService.getSpecialSeats(loginUser);
    }
    
}