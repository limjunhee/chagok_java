package com.example.chagok.event.service;

import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.EventOperationException;
import com.example.chagok.event.model.EventOperationException.Reason;
import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.EventStartRequest;
import com.example.chagok.event.model.dto.QueueResponse;
import com.example.chagok.event.model.QueueStatus;
import com.example.chagok.event.repository.EventRepository;
import com.example.chagok.event.repository.EventRepository.JoinResult;
import com.example.chagok.event.repository.EventRepository.WorkItem;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;

@Service
public class EventService {
    private final EventRepository repository;
    private final EventStreamService streams;
    private final EventProperties properties;
    private final AccessChecker accessChecker;
    private final MemberRepository memberRepository;
    private final EventWorker worker;

    public EventService(EventRepository repository, EventStreamService streams, EventProperties properties,
            AccessChecker accessChecker, MemberRepository memberRepository, EventWorker worker) {
        this.repository = repository;
        this.streams = streams;
        this.properties = properties;
        this.accessChecker = accessChecker;
        this.memberRepository = memberRepository;
        this.worker = worker;
    }

    public EventResponse start(LoginUser user, EventStartRequest request) {
        accessChecker.findAdmin(user);
        String name = request == null || request.name() == null ? properties.defaultName() : request.name().trim();
        int quantity = request == null || request.totalQuantity() == null
                ? properties.defaultQuantity() : request.totalQuantity();
        if (name.isBlank() || name.length() > 100 || quantity < 1 || quantity > 100_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이벤트 이름은 1~100자, 수량은 1~100000이어야 합니다.");
        }
        var result = repository.start(name, quantity);
        streams.publish();
        return result;
    }

    public EventResponse end(LoginUser user) {
        accessChecker.findAdmin(user);
        var result = execute(repository::end);
        streams.publish();
        return result;
    }

    public EventResponse getAdminEvent(LoginUser user) {
        accessChecker.findAdmin(user);
        return repository.getEvent();
    }

    public EventResponse getEvent(LoginUser user) {
        requireMember(user);
        return repository.getEvent();
    }

    public JoinResult join(LoginUser user) {
        requireMember(user);
        var result = execute(() -> repository.join(user.id()));
        if (result.status().status() == QueueStatus.WAITING && !worker.signal()) {
            if (result.newlyQueued()) {
                var item = new WorkItem(result.status().event().eventId(), result.status().ticketNumber());
                var rolledBack = repository.rollbackPending(user.id(), item);
                streams.publish();
                if (rolledBack.status() == QueueStatus.ISSUED) return new JoinResult(rolledBack, true);
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "발급 워커가 종료 중입니다. 잠시 후 다시 신청해주세요.");
        }
        if (result.newlyQueued()) streams.publish();
        return result;
    }

    public QueueResponse cancel(LoginUser user) {
        requireMember(user);
        var result = execute(() -> repository.cancel(user.id()));
        streams.publish();
        return result;
    }

    public QueueResponse getStatus(LoginUser user) {
        requireMember(user);
        return repository.getStatus(user.id());
    }

    public SseEmitter subscribe(LoginUser user) {
        requireMember(user);
        return streams.subscribe(user.id());
    }

    private void requireMember(LoginUser user) {
        accessChecker.requireLogin(user);
        if (!user.isMember()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "회원만 쿠폰 이벤트에 참여할 수 있습니다.");
        }
        var member = memberRepository.findById(user.id())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "존재하지 않는 회원입니다."));
        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "이벤트에 참여할 수 없는 계정 상태입니다.");
        }
    }

    private <T> T execute(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (EventOperationException error) {
            HttpStatus status = error.reason() == Reason.QUEUE_FULL
                    ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT;
            throw new ResponseStatusException(status, error.getMessage());
        }
    }
}
