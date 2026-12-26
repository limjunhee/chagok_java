package com.example.chagok.admin.service;

import java.time.LocalDateTime;

/**
 * 주차면 이탈(PARKED -> EXITING, OCCUPIED -> EMPTY) DB 트랜잭션 커밋 이후 발행되는 도메인 이벤트.
 * 향후 대기자 FCM 알림 등 후속 처리를 기존 Spring 이벤트 발행 패턴으로 연결하기 위한 확장 지점이다.
 */
public record WookExitSeatAvailableEvent(
        Long seatId,
        String seatNo,
        Long branchId,
        Long floorId,
        Long zoneId,
        String sessionId,
        String applyEventId,
        Long parkingRecordId,
        Long vehicleId,
        LocalDateTime occurredAt) {
}
