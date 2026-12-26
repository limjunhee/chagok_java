package com.example.chagok.report.model.dto;

// 주간 보고서 메일 설정 (조회 응답과 저장 요청에 같이 사용)
public record ReportMailSettingDto(
    String email,   // 보고서를 받을 이메일 (없다면 null)
    boolean enabled // 매주 월요일 자동 전송 여부
) {}
