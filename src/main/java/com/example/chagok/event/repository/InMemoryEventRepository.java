package com.example.chagok.event.repository;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Repository;

import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.EventEndReason;
import com.example.chagok.event.model.EventOperationException;
import com.example.chagok.event.model.EventOperationException.Reason;
import com.example.chagok.event.model.EventStatus;
import com.example.chagok.event.model.QueueStatus;
import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.QueueResponse;

@Repository
public class InMemoryEventRepository implements EventRepository {
    private final EventProperties properties;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayBlockingQueue<Participation> queue;
    // Map을 포함한 모든 상태는 같은 lock 안에서만 읽고 수정합니다.
    private final Map<Long, Participation> participants = new HashMap<>();
    private EventStatus eventStatus = EventStatus.READY;
    private EventEndReason endReason;
    private String eventId;
    private String name;
    private int totalQuantity;
    private int issuedQuantity;
    private long nextTicketNumber;
    private long revision;
    private Instant startedAt;
    private Instant endedAt;

    public InMemoryEventRepository(EventProperties properties, @Qualifier("eventClock") Clock clock) {
        this.properties = properties;
        this.clock = clock;
        name = properties.defaultName();
        totalQuantity = properties.defaultQuantity();
        queue = new ArrayBlockingQueue<>(properties.queueCapacity());
    }

    @Override
    public EventResponse start(String eventName, int quantity) {
        if (eventName == null || eventName.isBlank() || quantity < 1 || quantity > 100_000) {
            throw new IllegalArgumentException("이벤트 이름과 수량이 올바르지 않습니다.");
        }
        lock.lock();
        try {
            if (eventStatus == EventStatus.OPEN) {
                return eventSnapshot(); // 중복 시작은 기존 회차를 초기화하지 않습니다.
            }
            queue.clear();
            participants.clear();
            eventId = UUID.randomUUID().toString();
            name = eventName;
            totalQuantity = quantity;
            issuedQuantity = 0;
            nextTicketNumber = 0;
            eventStatus = EventStatus.OPEN;
            endReason = null;
            startedAt = clock.instant();
            endedAt = null;
            revision++;
            return eventSnapshot();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public EventResponse end() {
        lock.lock();
        try {
            if (eventStatus == EventStatus.READY) {
                throw new EventOperationException(Reason.NOT_OPEN, "아직 시작하지 않은 이벤트입니다.");
            }
            if (eventStatus == EventStatus.OPEN) {
                finish(EventEndReason.MANUAL, clock.instant());
                revision++;
            }
            return eventSnapshot();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public EventResponse getEvent() {
        lock.lock();
        try {
            return eventSnapshot();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public JoinResult join(long memberId) {
        lock.lock();
        try {
            Participation existing = participants.get(memberId);
            if (existing != null && existing.status != QueueStatus.CANCELLED) {
                return new JoinResult(snapshot(memberId, positions(), eventSnapshot()), false);
            }
            if (eventStatus != EventStatus.OPEN) {
                throw new EventOperationException(Reason.NOT_OPEN, "현재 신청할 수 있는 이벤트가 없습니다.");
            }
            Participation entry = new Participation(memberId, nextTicketNumber + 1, clock.instant());
            if (!queue.offer(entry)) {
                throw new EventOperationException(Reason.QUEUE_FULL, "대기열이 가득 찼습니다. 잠시 후 다시 신청해주세요.");
            }
            nextTicketNumber++;
            participants.put(memberId, entry);
            revision++;
            return new JoinResult(snapshot(memberId, positions(), eventSnapshot()), true);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public QueueResponse cancel(long memberId) {
        lock.lock();
        try {
            Participation entry = participants.get(memberId);
            if (entry == null || entry.status == QueueStatus.CANCELLED) {
                return snapshot(memberId, positions(), eventSnapshot());
            }
            if (entry.status == QueueStatus.ISSUED) {
                throw new EventOperationException(Reason.ALREADY_ISSUED, "이미 쿠폰이 발급되어 대기 취소를 할 수 없습니다.");
            }
            if (entry.status != QueueStatus.WAITING) {
                throw new EventOperationException(Reason.NOT_WAITING, "현재 대기 중인 신청이 아닙니다.");
            }
            queue.remove(entry);
            entry.status = QueueStatus.CANCELLED;
            entry.cancelledAt = clock.instant();
            revision++;
            return snapshot(memberId, positions(), eventSnapshot());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public QueueResponse getStatus(long memberId) {
        lock.lock();
        try {
            return snapshot(memberId, positions(), eventSnapshot());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Map<Long, QueueResponse> getStatuses(Collection<Long> memberIds) {
        lock.lock();
        try {
            Map<Long, Integer> positions = positions();
            EventResponse event = eventSnapshot();
            Map<Long, QueueResponse> result = new LinkedHashMap<>();
            for (Long memberId : memberIds) {
                result.put(memberId, snapshot(memberId, positions, event));
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<QueueResponse> processNext() {
        lock.lock();
        try {
            if (eventStatus != EventStatus.OPEN) {
                return Optional.empty();
            }
            Participation entry = queue.poll();
            if (entry == null) {
                return Optional.empty();
            }
            Instant now = clock.instant();
            entry.status = QueueStatus.ISSUED;
            entry.issuedAt = now;
            entry.couponCode = "TEST-" + eventId + "-" + entry.ticketNumber;
            issuedQuantity++;
            if (issuedQuantity == totalQuantity) {
                finish(EventEndReason.SOLD_OUT, now);
            }
            revision++;
            return Optional.of(snapshot(entry.memberId, positions(), eventSnapshot()));
        } finally {
            lock.unlock();
        }
    }

    private void finish(EventEndReason reason, Instant now) {
        eventStatus = EventStatus.ENDED;
        endReason = reason;
        endedAt = now;
        QueueStatus terminal = reason == EventEndReason.SOLD_OUT ? QueueStatus.SOLD_OUT : QueueStatus.EVENT_ENDED;
        for (Participation entry : queue) {
            entry.status = terminal;
        }
        queue.clear();
    }

    private Map<Long, Integer> positions() {
        Map<Long, Integer> positions = new HashMap<>();
        int position = 1;
        for (Participation entry : queue) {
            positions.put(entry.memberId, position++);
        }
        return positions;
    }

    private EventResponse eventSnapshot() {
        return new EventResponse(eventId, name, eventStatus, endReason, totalQuantity, issuedQuantity,
                totalQuantity - issuedQuantity, queue.size(), properties.queueCapacity(), startedAt, endedAt, revision);
    }

    private QueueResponse snapshot(long memberId, Map<Long, Integer> positions, EventResponse event) {
        Participation entry = participants.get(memberId);
        if (entry == null) {
            return new QueueResponse(event, memberId, QueueStatus.NOT_JOINED, null, null, null,
                    null, null, null, null, revision);
        }
        Integer position = positions.get(memberId);
        return new QueueResponse(event, memberId, entry.status, entry.ticketNumber, position,
                position == null ? null : position - 1, entry.couponCode,
                entry.joinedAt, entry.issuedAt, entry.cancelledAt, revision);
    }

    private static final class Participation {
        private final long memberId;
        private final long ticketNumber;
        private final Instant joinedAt;
        private QueueStatus status = QueueStatus.WAITING;
        private Instant issuedAt;
        private Instant cancelledAt;
        private String couponCode;

        private Participation(long memberId, long ticketNumber, Instant joinedAt) {
            this.memberId = memberId;
            this.ticketNumber = ticketNumber;
            this.joinedAt = joinedAt;
        }
    }
}
