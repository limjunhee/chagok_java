package com.example.chagok.report.model.dto;

import java.time.LocalDateTime;

// 주간 리포트에 쓸 숫자들의 모임(응답 전용)
public record WeeklyStatsDto(
    String branchName,              // 어느 지점의 리포트를 만들지 
    
    LocalDateTime from,             // 이번 주 월요일 00:00
    LocalDateTime to,               // 바로 지금
    LocalDateTime lastFrom,         // 지난 주 월요일 00:00
    LocalDateTime lastTo,           // 지난 주 같은 요일, 같은 시각
    
    Compare entries,                // 입차 수 비교
    Compare exits,                  // 출차 수 비교

    Integer peakHour,               // 이번 주 입차가 가장 많은 시간대 (기록이 없다면 null)
    long peakHourEntries,           // 그 시간대의 입차 수

    Long avgParkedMinutes,          // 이번 주 출차 차량의 평균 주차 시간(분) (출차가 없다면 null)

    long unpaidExits,               // 이번 주 미정산 출차 수
    long needsCheck                 // 이번 주 입차 중 아직 확인이 필요한 기록 수
) {
    // 이번 주와 지난 주 비교
    // (LLM이 마음대로 계산하여 오차가 일어나지 않도록 미리 계산)
    public record Compare(long current, long last, long diff, Integer diffPercent) {
        public static Compare of(long current, long last){
            long diff = current - last;
            // 지난주가 0이면 나눌 수 없으므로 퍼센트는 null
            Integer percent = (last == 0) ? null : (int) Math.round(diff * 100.0 / last);
            return new Compare(current, last, diff, percent);
        }
    }
}
