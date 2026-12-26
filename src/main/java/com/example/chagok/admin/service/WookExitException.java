package com.example.chagok.admin.service;

import java.util.Map;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public class WookExitException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String sessionId;
    private final Map<String, Object> details;

    public WookExitException(HttpStatus status, String code, String message) {
        this(status, code, message, null, null);
    }

    public WookExitException(
            HttpStatus status,
            String code,
            String message,
            String sessionId,
            Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.sessionId = sessionId;
        this.details = details;
    }

    public static WookExitException badRequest(String code, String message) {
        return new WookExitException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static WookExitException forbidden(String code, String message) {
        return new WookExitException(HttpStatus.FORBIDDEN, code, message);
    }

    public static WookExitException notFound(String code, String message) {
        return new WookExitException(HttpStatus.NOT_FOUND, code, message);
    }

    public static WookExitException conflict(String code, String message) {
        return new WookExitException(HttpStatus.CONFLICT, code, message);
    }

    public static WookExitException conflict(String code, String message, Map<String, Object> details) {
        return new WookExitException(HttpStatus.CONFLICT, code, message, null, details);
    }

    public static WookExitException unprocessable(String code, String message) {
        return new WookExitException(HttpStatus.valueOf(422), code, message);
    }

    public static WookExitException tooManyRequests(String code, String message) {
        return new WookExitException(HttpStatus.TOO_MANY_REQUESTS, code, message);
    }

    public static WookExitException payloadTooLarge(String code, String message) {
        return new WookExitException(HttpStatus.PAYLOAD_TOO_LARGE, code, message);
    }

    public static WookExitException insufficientStorage(String code, String message) {
        return new WookExitException(HttpStatus.INSUFFICIENT_STORAGE, code, message);
    }

    public static WookExitException serviceUnavailable(String code, String message) {
        return new WookExitException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }

    public static WookExitException sessionNotFound() {
        return notFound("EXIT_SESSION_NOT_FOUND", "출차 분석 세션을 찾을 수 없습니다.");
    }
}
