package com.example.chagok.admin.service;

import java.util.Map;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public class WookLiveParkingException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String sessionId;
    private final Map<String, Object> details;

    public WookLiveParkingException(HttpStatus status, String code, String message) {
        this(status, code, message, null, null);
    }

    public WookLiveParkingException(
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

    public static WookLiveParkingException from(WookLiveAnalysisException cause) {
        return new WookLiveParkingException(
                cause.getStatus(),
                cause.getCode(),
                cause.getMessage(),
                cause.getSessionId(),
                cause.getDetails());
    }

    public static WookLiveParkingException badRequest(String code, String message) {
        return new WookLiveParkingException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static WookLiveParkingException forbidden(String code, String message) {
        return new WookLiveParkingException(HttpStatus.FORBIDDEN, code, message);
    }

    public static WookLiveParkingException notFound(String code, String message) {
        return new WookLiveParkingException(HttpStatus.NOT_FOUND, code, message);
    }

    public static WookLiveParkingException conflict(String code, String message) {
        return new WookLiveParkingException(HttpStatus.CONFLICT, code, message);
    }

    public static WookLiveParkingException payloadTooLarge(String code, String message) {
        return new WookLiveParkingException(HttpStatus.PAYLOAD_TOO_LARGE, code, message);
    }

    public static WookLiveParkingException unprocessable(String code, String message) {
        return new WookLiveParkingException(HttpStatus.valueOf(422), code, message);
    }

    public static WookLiveParkingException tooManyRequests(String code, String message) {
        return new WookLiveParkingException(HttpStatus.TOO_MANY_REQUESTS, code, message);
    }

    public static WookLiveParkingException insufficientStorage(String code, String message) {
        return new WookLiveParkingException(HttpStatus.INSUFFICIENT_STORAGE, code, message);
    }

    public static WookLiveParkingException serviceUnavailable(String code, String message) {
        return new WookLiveParkingException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }

    public static WookLiveParkingException sessionNotFound() {
        return notFound("LIVE_PARKING_SESSION_NOT_FOUND", "실시간 주차분석 세션을 찾을 수 없습니다.");
    }
}
