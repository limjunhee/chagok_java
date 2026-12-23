package com.example.chagok.dashboard.model.dto;

import java.time.LocalDateTime;
import java.util.List;

// '대시보드' 페이지에 현 지점의 현황을 응답만 받는 용도이므로 다른 DTO와 다르게 record 클래스로 작성 -> 값 변경 불가능, 응답받아 조회만 가능하다
public record DashboardDto(
        Long branchId,
        String branchName,
        String period,          // today, 7d, 30d
        LocalDateTime from,     // 입차·출차 집계 시작 (포함)
        LocalDateTime to,       // 입차·출차 집계 끝 (미포함)
        SeatCount seat,         // 지점 전체 주차면 (사용 중인 층·구역·면만)
        List<FloorSeat> floors, // 층별 주차면 (층 순서대로)
        long entries,           // 기간 내 입차 수
        long exits,             // 기간 내 출차 수
        long parkedNow,         // 지금 주차장 안에 있는 차량 (출차 전 기록)
        long needsCheck         // 지금 확인 필요(NEEDS_CHECK) 기록 수
) {
    // 지점 전체 주차면 개수 4개를 하나로 묶음
    // seat 필드에서 쓰임
    public record SeatCount(long total, long occupied, long empty, long unknown) {
    }

    // 층 하나의 주차면 개수 + 층 정보를 묶음
    // floors 필드에서 쓰임, List 형태, 층 개수만큼
    public record FloorSeat(Long floorId, String floorName, long total, long occupied, long empty, long unknown) {
    }
}
