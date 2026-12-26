package com.example.chagok.admin.service;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public class WookAdminApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Object details;

    public WookAdminApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public WookAdminApiException(HttpStatus status, String code, String message, Object details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public static WookAdminApiException badRequest(String code, String message) {
        return new WookAdminApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static WookAdminApiException forbidden(String code, String message) {
        return new WookAdminApiException(HttpStatus.FORBIDDEN, code, message);
    }

    public static WookAdminApiException notFound(String code, String message) {
        return new WookAdminApiException(HttpStatus.NOT_FOUND, code, message);
    }

    public static WookAdminApiException conflict(String code, String message) {
        return new WookAdminApiException(HttpStatus.CONFLICT, code, message);
    }

    public static WookAdminApiException conflict(String code, String message, Object details) {
        return new WookAdminApiException(HttpStatus.CONFLICT, code, message, details);
    }
}
