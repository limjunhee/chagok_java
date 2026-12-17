package com.example.chagok.event.model;

// 저장소는 HTTP 응답 대신 실패 이유를 반환하고, Service가 응답 코드로 변환합니다.
public class EventOperationException extends RuntimeException {

    public enum Reason { NOT_OPEN, QUEUE_FULL, ALREADY_ISSUED, NOT_WAITING }

    private final Reason reason;

    public EventOperationException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
