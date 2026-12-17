package com.example.chagok.event.model.dto;

import java.time.Instant;

import com.example.chagok.event.model.EventEndReason;
import com.example.chagok.event.model.EventStatus;

public record EventResponse(
        String eventId,
        String name,
        EventStatus status,
        EventEndReason endReason,
        int totalQuantity,
        int issuedQuantity,
        int remainingQuantity,
        int waitingCount,
        int queueCapacity,
        Instant startedAt,
        Instant endedAt,
        long revision) {
}
