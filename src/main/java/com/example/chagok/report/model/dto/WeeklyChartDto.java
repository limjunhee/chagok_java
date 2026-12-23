package com.example.chagok.report.model.dto;

import java.util.List;

// 주간 보고서(PDF) 화면에 보낼 응답: 끝난 주의 숫자 + 그래프용 집계
public record WeeklyChartDto(
    WeeklyStatsDto stats,       // 핵심 숫자 (AI 주간 요약과 같은 집계)
                                // -> 입차 수, 정산 요금과 같은 핵심 숫자를 이미 WeeklyStatsService가 세고 있으니 통째로 담아서 가져옴
    long lastUnpaidExits,       // 전주 출차 중 아직 정산하지 않은 차량 수
    List<Day> days,             // 월요일 ~ 일요일 7칸
    List<BusyHour> busyHours    // 입차가 1대 이상 있었던 요일·시간만
) {
    // 요일 하나 -> 보고하는 주와 전주를 나란히 비교하기
    public record Day(String day, long entries, long lastEntries, long paidFee, long lastPaidFee) {
    }

    // 혼잡표 한 칸 (dayIndex: 0 = 월요일 ~ 6 = 일요일)
    public record BusyHour(int dayIndex, int hour, long entries) {
    }
}
