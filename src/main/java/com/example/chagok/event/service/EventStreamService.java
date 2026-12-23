package com.example.chagok.event.service;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.dto.QueueResponse;
import com.example.chagok.event.repository.EventRepository;

@Service
public class EventStreamService {
    private static final Logger log = LoggerFactory.getLogger(EventStreamService.class);
    private final EventRepository repository;
    private final EventProperties properties;
    private final TaskExecutor executor;
    private final Clock clock;
    private final Object connectionLock = new Object();
    private final Map<Long, List<Connection>> connections = new HashMap<>();

    public EventStreamService(EventRepository repository, EventProperties properties,
            @Qualifier("eventSseExecutor") TaskExecutor executor, @Qualifier("eventClock") Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.executor = executor;
        this.clock = clock;
    }

    public SseEmitter subscribe(long memberId) {
        Connection connection = new Connection(memberId, createEmitter());
        synchronized (connectionLock) {
            var list = connections.computeIfAbsent(memberId, ignored -> new ArrayList<>());
            if (list.size() >= properties.maxConnectionsPerMember()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "회원별 이벤트 연결 한도를 초과했습니다.");
            }
            list.add(connection);
        }
        connection.emitter.onCompletion(() -> remove(connection));
        connection.emitter.onTimeout(() -> close(connection));
        connection.emitter.onError(error -> remove(connection));
        if (!dispatch(connection, repository.getStatus(memberId))) {
            close(connection);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "실시간 연결이 혼잡합니다. 잠시 후 다시 연결해주세요.");
        }
        return connection.emitter;
    }

    protected SseEmitter createEmitter() {
        return new SseEmitter(properties.sseTimeoutMs());
    }

    // 시작·접수·취소·발급·종료가 발생한 뒤 호출합니다. 상태 조회용 주기 작업은 없습니다.
    public void publish() {
        var targets = targets();
        if (targets.isEmpty()) return;
        var snapshots = repository.getStatuses(targets.keySet());
        targets.forEach((memberId, list) -> {
            for (Connection connection : list) dispatch(connection, snapshots.get(memberId));
        });
    }

    // 프록시/클라이언트의 유휴 연결 종료를 방지하는 연결 유지 신호만 주기적으로 보냅니다.
    @Scheduled(fixedDelayString = "${app.event.sse-heartbeat-ms:15000}", scheduler = "eventHeartbeatScheduler")
    public void heartbeat() {
        targets().values().forEach(list -> list.forEach(connection -> {
            if (clock.millis() - connection.lastSentAt >= properties.sseHeartbeatMs()) {
                connection.pingRequested.set(true);
                schedule(connection);
            }
        }));
    }

    private Map<Long, List<Connection>> targets() {
        synchronized (connectionLock) {
            Map<Long, List<Connection>> snapshot = new HashMap<>();
            connections.forEach((id, list) -> snapshot.put(id, List.copyOf(list)));
            return snapshot;
        }
    }

    private boolean dispatch(Connection connection, QueueResponse snapshot) {
        if (connection.closed.get()) return false;
        if (snapshot.revision() <= connection.lastRevision) return true;
        connection.pending.accumulateAndGet(snapshot, (previous, next) ->
                previous == null || next.revision() > previous.revision() ? next : previous);
        return schedule(connection);
    }

    private boolean schedule(Connection connection) {
        if (connection.closed.get()) return false;
        if (!connection.sending.compareAndSet(false, true)) return true;
        try {
            executor.execute(() -> sendPending(connection));
            return true;
        } catch (TaskRejectedException error) {
            connection.sending.set(false);
            // 발급 결과를 조용히 누락시키지 않고 재연결 시 최신 스냅샷을 받게 합니다.
            log.debug("이벤트 SSE 전송이 혼잡하여 연결을 정리합니다.");
            close(connection);
            return false;
        }
    }

    private void sendPending(Connection connection) {
        try {
            while (!connection.closed.get()) {
                QueueResponse snapshot = connection.pending.getAndSet(null);
                boolean ping = connection.pingRequested.getAndSet(false);
                if (snapshot == null && !ping) return;
                if (snapshot != null && snapshot.revision() > connection.lastRevision) {
                    String eventId = snapshot.event().eventId() == null ? "ready" : snapshot.event().eventId();
                    connection.emitter.send(SseEmitter.event().name("queue-status")
                            .id(eventId + ":" + snapshot.revision()).data(snapshot));
                    connection.lastRevision = snapshot.revision();
                    connection.lastSentAt = clock.millis();
                } else if (ping && clock.millis() - connection.lastSentAt >= properties.sseHeartbeatMs()) {
                    connection.emitter.send(SseEmitter.event().comment("ping"));
                    connection.lastSentAt = clock.millis();
                }
            }
        } catch (IOException | RuntimeException error) {
            close(connection);
        } finally {
            connection.sending.set(false);
            // 전송 중 도착한 최신 결과도 이어서 보냅니다. 다음 상태 변경을 기다리지 않습니다.
            if (!connection.closed.get()
                    && (connection.pending.get() != null || connection.pingRequested.get())) schedule(connection);
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void closeConnections() {
        targets().values().forEach(list -> list.forEach(this::close));
    }

    private void close(Connection connection) {
        if (remove(connection)) connection.emitter.complete();
    }

    private boolean remove(Connection connection) {
        if (!connection.closed.compareAndSet(false, true)) return false;
        synchronized (connectionLock) {
            var list = connections.get(connection.memberId);
            if (list != null) {
                list.remove(connection);
                if (list.isEmpty()) connections.remove(connection.memberId);
            }
        }
        // 연결 종료는 대기 취소가 아닙니다.
        return true;
    }

    private static final class Connection {
        private final long memberId;
        private final SseEmitter emitter;
        private final AtomicBoolean sending = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean pingRequested = new AtomicBoolean();
        private final AtomicReference<QueueResponse> pending = new AtomicReference<>();
        private volatile long lastRevision = -1;
        private volatile long lastSentAt;

        private Connection(long memberId, SseEmitter emitter) {
            this.memberId = memberId;
            this.emitter = emitter;
        }
    }
}
