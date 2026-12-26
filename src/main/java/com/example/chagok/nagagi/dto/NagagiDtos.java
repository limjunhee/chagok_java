package com.example.chagok.nagagi.dto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

public final class NagagiDtos {

    public static final int SCHEMA_VERSION = 1;

    private NagagiDtos() {
    }

    public record SessionAcceptedResponse(
            String sessionId,
            String analysisStatus,
            long lastSeq,
            String mediaUrl) {
    }

    public record SessionDetailResponse(
            String sessionId,
            String analysisStatus,
            int progress,
            long lastSeq,
            String mediaUrl,
            List<DetectionItem> detections) {
    }

    public record SessionCancelResponse(
            String sessionId,
            String analysisStatus) {
    }

    public record DetectionItem(
            String detectionId,
            String plateNumber,
            String recognitionStatus,
            Long videoTimeMs,
            LocalDateTime recognizedAt,
            Long vehicleId,
            Long memberId,
            Long recordId,
            String recordStatus,
            LocalDateTime entryTime,
            LocalDateTime exitTime,
            Long parkedMinutes,
            Long freeMinutes,
            Integer totalFee,
            Integer paidAmount,
            Integer amountDue,
            String paymentState,
            String pushStatus,
            boolean canExit,
            String blockReason) {
    }

    public record AdminExitRequest(String requestId) {
    }

    public record StreamEventEnvelope(
            int schemaVersion,
            String sessionId,
            long seq,
            String type,
            Object data) {
        public static StreamEventEnvelope of(String sessionId, long seq, String type, Object data) {
            return new StreamEventEnvelope(SCHEMA_VERSION, sessionId, seq, type, data);
        }
    }

    public record StartedEventData(
            String analysisStatus,
            Long branchId,
            String mediaUrl) {
    }

    public record ProgressEventData(
            int progress,
            Long processedUntilMs) {
    }

    public record CompletedEventData(
            String analysisStatus,
            int progress,
            String mediaUrl,
            String errorCode,
            String errorMessage) {
    }

    public record ErrorEventData(
            String code,
            String message) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record NagagiErrorResponse(
            String code,
            String message,
            Map<String, Object> details) {
        public NagagiErrorResponse(String code, String message) {
            this(code, message, null);
        }
    }
}
