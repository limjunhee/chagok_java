package com.example.chagok.config.error;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

// 모든 오류 응답의 공통 모양 (React, Flutter, FastAPI가 같은 형식으로 받음)
// 예: { "status": 409, "error": "CONFLICT", "message": "이미 사용 중인 아이디입니다.", "path": "/post_member" }
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(
        int status,
        String error,
        String message,
        String path,
        String code,
        @JsonProperty("session_id") String sessionId,
        Map<String, Object> details) {

    public ApiErrorResponse(int status, String error, String message, String path) {
        this(status, error, message, path, null, null, null);
    }
}
