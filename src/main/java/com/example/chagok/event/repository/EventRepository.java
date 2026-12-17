package com.example.chagok.event.repository;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.QueueResponse;

// 메모리 저장소의 경계입니다. Redis도 같은 계약으로 구현할 수 있습니다.
public interface EventRepository {
    EventResponse start(String name, int totalQuantity);
    EventResponse end();
    EventResponse getEvent();
    JoinResult join(long memberId);
    QueueResponse cancel(long memberId);
    QueueResponse getStatus(long memberId);
    Map<Long, QueueResponse> getStatuses(Collection<Long> memberIds);

    // 큐 꺼내기·수량 차감·발급 기록·소진 종료를 하나의 원자적 작업으로 처리합니다.
    Optional<QueueResponse> processNext();

    record JoinResult(QueueResponse status, boolean newlyQueued) { }
}
