package com.example.chagok.event.service;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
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
        Connection connection = new Connection(memberId, new SseEmitter(properties.sseTimeoutMs()));
        synchronized (connectionLock) {
            List<Connection> memberConnections = connections.computeIfAbsent(memberId, ignored -> new ArrayList<>());
            if (memberConnections.size() >= properties.maxConnectionsPerMember()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "회원별 이벤트 연결 한도를 초과했습니다.");
            }
            memberConnections.add(connection);
        }
        connection.emitter.onCompletion(() -> remove(connection));
        connection.emitter.onTimeout(() -> close(connection));
        connection.emitter.onError(error -> remove(connection));
        if (!dispatch(connection, repository.getStatus(memberId), true)) {
            close(connection);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "실시간 연결이 혼잡합니다. 잠시 후 다시 연결해주세요.");
        }
        return connection.emitter;
    }

    @Scheduled(fixedDelayString = "${app.event.sse-publish-interval-ms:1000}", scheduler = "eventStreamScheduler")
    public void publish() {
        Map<Long, List<Connection>> targets = new HashMap<>();
        synchronized (connectionLock) {
            connections.forEach((memberId, list) -> targets.put(memberId, List.copyOf(list)));
        }
        if (targets.isEmpty()) {
            return;
        }
        Map<Long, QueueResponse> snapshots = repository.getStatuses(targets.keySet());
        targets.forEach((memberId, list) -> {
            for (Connection connection : list) {
                dispatch(connection, snapshots.get(memberId), false);
            }
        });
    }

    @EventListener(ContextClosedEvent.class)
    public void closeConnections() {
        List<Connection> targets;
        synchronized (connectionLock) {
            targets = connections.values().stream().flatMap(List::stream).toList();
        }
        targets.forEach(this::close);
    }

    private boolean dispatch(Connection connection, QueueResponse snapshot, boolean initial) {
        if (connection.closed.get()) {
            return false;
        }
        boolean changed = snapshot.revision() > connection.lastRevision;
        boolean heartbeatDue = clock.millis() - connection.lastSentAt >= properties.sseHeartbeatMs();
        if (!initial && !changed && !heartbeatDue) {
            return true;
        }
        // 느린 연결 하나에 전송 작업이 계속 쌓이지 않게 연결당 하나만 실행합니다.
        if (!connection.sending.compareAndSet(false, true)) {
            return true;
        }
        try {
            executor.execute(() -> {
                try {
                    if (connection.closed.get()) {
                        return;
                    }
                    if (snapshot.revision() > connection.lastRevision) {
                        String eventId = snapshot.event().eventId() == null ? "ready" : snapshot.event().eventId();
                        connection.emitter.send(SseEmitter.event().name("queue-status")
                                .id(eventId + ":" + snapshot.revision()).data(snapshot));
                        connection.lastRevision = snapshot.revision();
                    } else if (clock.millis() - connection.lastSentAt >= properties.sseHeartbeatMs()) {
                        connection.emitter.send(SseEmitter.event().comment("ping"));
                    }
                    connection.lastSentAt = clock.millis();
                } catch (IOException | RuntimeException error) {
                    close(connection);
                } finally {
                    connection.sending.set(false);
                }
            });
            return true;
        } catch (TaskRejectedException error) {
            connection.sending.set(false);
            log.debug("이벤트 SSE 전송이 혼잡하여 다음 주기에 재시도합니다.");
            return false;
        }
    }

    private void close(Connection connection) {
        remove(connection);
        connection.emitter.complete();
    }

    private void remove(Connection connection) {
        if (!connection.closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (connectionLock) {
            List<Connection> memberConnections = connections.get(connection.memberId);
            if (memberConnections != null) {
                memberConnections.remove(connection);
                if (memberConnections.isEmpty()) {
                    connections.remove(connection.memberId);
                }
            }
        }
        // 연결 종료는 대기 취소가 아닙니다. 큐와 발급 결과는 그대로 유지합니다.
    }

    private static final class Connection {
        private final long memberId;
        private final SseEmitter emitter;
        private final AtomicBoolean sending = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile long lastRevision = -1;
        private volatile long lastSentAt;

        private Connection(long memberId, SseEmitter emitter) {
            this.memberId = memberId;
            this.emitter = emitter;
        }
    }
}
