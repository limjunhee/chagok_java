package com.example.chagok.event.model.dto;

import java.time.Instant;

import com.example.chagok.event.model.QueueStatus;

// position은 현재 순위, ticketNumber는 취소자가 생겨도 바뀌지 않는 접수번호입니다.
public record QueueResponse(
        EventResponse event,
        Long memberId,
        QueueStatus status,
        Long ticketNumber,
        Integer position,
        Integer aheadCount,
        String couponCode,
        Instant joinedAt,
        Instant issuedAt,
        Instant cancelledAt,
        long revision) {
}
