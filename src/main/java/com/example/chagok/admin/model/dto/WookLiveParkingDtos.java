package com.example.chagok.admin.model.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public final class WookLiveParkingDtos {

    private WookLiveParkingDtos() {
    }

    public record SessionAcceptedResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status) {
    }

    public record SessionCancelResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status) {
    }

    public record SessionError(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message) {
    }

    public record SessionStatusResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status,
            @JsonProperty("stage") String stage,
            @JsonProperty("processed_frames") Integer processedFrames,
            @JsonProperty("total_frames") Integer totalFrames,
            @JsonProperty("video_url") String videoUrl,
            @JsonProperty("error") SessionError error) {
    }
}
