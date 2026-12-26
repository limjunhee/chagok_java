package com.example.chagok.nagagi;

import java.util.Map;

import org.springframework.http.HttpStatus;

public class NagagiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    public NagagiException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public NagagiException(HttpStatus status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public static NagagiException badRequest(String code, String message) {
        return new NagagiException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static NagagiException forbidden(String code, String message) {
        return new NagagiException(HttpStatus.FORBIDDEN, code, message);
    }

    public static NagagiException notFound(String code, String message) {
        return new NagagiException(HttpStatus.NOT_FOUND, code, message);
    }

    public static NagagiException conflict(String code, String message) {
        return new NagagiException(HttpStatus.CONFLICT, code, message);
    }

    public static NagagiException conflict(String code, String message, Map<String, Object> details) {
        return new NagagiException(HttpStatus.CONFLICT, code, message, details);
    }

    public static NagagiException payloadTooLarge(String code, String message) {
        return new NagagiException(HttpStatus.CONTENT_TOO_LARGE, code, message);
    }

    public static NagagiException tooManyRequests(String code, String message) {
        return new NagagiException(HttpStatus.TOO_MANY_REQUESTS, code, message);
    }

    public static NagagiException insufficientStorage(String code, String message) {
        return new NagagiException(HttpStatus.INSUFFICIENT_STORAGE, code, message);
    }

    public static NagagiException serviceUnavailable(String code, String message) {
        return new NagagiException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }
}
