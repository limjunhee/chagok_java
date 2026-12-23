package com.example.chagok.report.model.dto;

import java.util.List;

// 주간 AI 리포트 화면에 보낼 응답 (숫자+AI 요약)
public record WeeklyReportDto(
    WeeklyStatsDto stats,   // 집계 숫자 (AI가 실패해도 항상 있다)
    String report,          // AI 요약문 (만들지 못했으면 null)
    List<Rule> rules,       // 요약에 사용한 운영 규정
    String notice           // 요약을 만들지 못한 이유(정상적으로 만들었으면 null)
) {
    // 운영 규정 한 조항
    public record Rule(String title, String content, double score) {
    }

    // Python이 돌려주는 응답 모양
    public record AiReport(String report, List<Rule> rules) {
    }
}