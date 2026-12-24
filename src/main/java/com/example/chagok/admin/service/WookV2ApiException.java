package com.example.chagok.admin.service;

import java.util.Map;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public class WookV2ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String sessionId;
    private final Map<String, Object> details;

    public WookV2ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null, null);
    }

    public WookV2ApiException(
            HttpStatus status, String code, String message, String sessionId, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.sessionId = sessionId;
        this.details = details;
    }

    public static WookV2ApiException sessionNotFound() {
        return new WookV2ApiException(
                HttpStatus.NOT_FOUND, "ANALYSIS_SESSION_NOT_FOUND", "분석 세션을 찾을 수 없습니다.");
    }

    public static WookV2ApiException alreadyRunning(String activeSessionId) {
        return new WookV2ApiException(
                HttpStatus.CONFLICT,
                "ANALYSIS_ALREADY_RUNNING",
                "이미 진행 중인 분석 세션이 있습니다.",
                activeSessionId,
                Map.of("session_id", activeSessionId));
    }

    public static WookV2ApiException eventHistoryTruncated(
            String sessionId, long requestedAfter, long oldestEventSeq, long lastEventSeq) {
        return new WookV2ApiException(
                HttpStatus.CONFLICT,
                "EVENT_HISTORY_TRUNCATED",
                "요청한 이벤트 구간이 버퍼에서 정리되어 스냅샷을 다시 조회해야 합니다.",
                sessionId,
                Map.of(
                        "requested_after", requestedAfter,
                        "oldest_event_seq", oldestEventSeq,
                        "last_event_seq", lastEventSeq));
    }

    public static WookV2ApiException staleVersion(int expectedVersion, int currentVersion) {
        return new WookV2ApiException(
                HttpStatus.CONFLICT,
                "STALE_VEHICLE_VERSION",
                "차량 주차 상태 버전이 변경되었습니다. 최신 상태를 확인한 뒤 다시 저장해 주세요.",
                null,
                Map.of("expected_version", expectedVersion, "current_version", currentVersion));
    }

    public static WookV2ApiException seatConflict(String message) {
        return new WookV2ApiException(HttpStatus.CONFLICT, "SEAT_CONFLICT", message);
    }

    public static WookV2ApiException savePreconditionFailed(String message) {
        return new WookV2ApiException(HttpStatus.valueOf(422), "SAVE_PRECONDITION_FAILED", message);
    }

    public static WookV2ApiException analysisCanceled(String sessionId) {
        return new WookV2ApiException(
                HttpStatus.CONFLICT,
                "ANALYSIS_CANCELED",
                "취소된 분석 세션에서는 저장할 수 없습니다.",
                sessionId,
                Map.of("session_id", sessionId));
    }
}
