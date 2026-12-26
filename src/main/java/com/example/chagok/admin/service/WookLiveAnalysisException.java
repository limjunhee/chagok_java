package com.example.chagok.admin.service;

import java.util.Map;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public class WookLiveAnalysisException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String sessionId;
    private final Map<String, Object> details;

    public WookLiveAnalysisException(HttpStatus status, String code, String message) {
        this(status, code, message, null, null);
    }

    public WookLiveAnalysisException(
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

    public static WookLiveAnalysisException badRequest(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static WookLiveAnalysisException forbidden(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.FORBIDDEN, code, message);
    }

    public static WookLiveAnalysisException notFound(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.NOT_FOUND, code, message);
    }

    public static WookLiveAnalysisException conflict(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.CONFLICT, code, message);
    }

    public static WookLiveAnalysisException unprocessable(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.valueOf(422), code, message);
    }

    public static WookLiveAnalysisException tooManyRequests(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.TOO_MANY_REQUESTS, code, message);
    }

    public static WookLiveAnalysisException payloadTooLarge(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.PAYLOAD_TOO_LARGE, code, message);
    }

    public static WookLiveAnalysisException insufficientStorage(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.INSUFFICIENT_STORAGE, code, message);
    }

    public static WookLiveAnalysisException serviceUnavailable(String code, String message) {
        return new WookLiveAnalysisException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }

    public static WookLiveAnalysisException sessionNotFound() {
        return notFound("LIVE_ANALYSIS_SESSION_NOT_FOUND", "실시간 분석 세션을 찾을 수 없습니다.");
    }
}
