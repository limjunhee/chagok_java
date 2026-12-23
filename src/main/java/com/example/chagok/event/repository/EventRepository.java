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

    // FIFO 순서로 신청을 꺼내 쿠폰 한 장을 확보합니다. 확보+발급 수량은 총수량 이하입니다.
    Optional<WorkItem> reserveNext();
    void releaseReservation(WorkItem item);
    boolean awaitReady(WorkItem item, long delayMs) throws InterruptedException;
    Optional<QueueResponse> processNext(WorkItem item);
    QueueResponse rollbackPending(long memberId, WorkItem item);

    record JoinResult(QueueResponse status, boolean newlyQueued) { }
    record WorkItem(String eventId, long ticketNumber) { }
}
