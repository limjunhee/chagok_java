package com.example.chagok.admin.model.dto;

import java.time.LocalDateTime;
import java.util.List;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.fasterxml.jackson.annotation.JsonProperty;

public final class WookLiveAnalysisDtos {

    private WookLiveAnalysisDtos() {
    }

    public record SessionAcceptedResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status) {
    }

    public record SessionCancelResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status) {
    }

    public record ParkingContextSeat(
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("polygon") List<List<Double>> polygon) {
    }

    public record ParkingContext(
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("reference_width") int referenceWidth,
            @JsonProperty("reference_height") int referenceHeight,
            @JsonProperty("seats") List<ParkingContextSeat> seats) {
    }

    public record ConfidenceSnapshot(
            @JsonProperty("vehicle_detection") Double vehicleDetection,
            @JsonProperty("plate_detection") Double plateDetection,
            @JsonProperty("ocr_vote_agreement") Double ocrVoteAgreement) {
    }

    public record ReactEventEnvelope(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("event_seq") long eventSeq,
            @JsonProperty("source") String source,
            @JsonProperty("type") String type,
            @JsonProperty("video_time_ms") Long videoTimeMs,
            @JsonProperty("data") Object data) {
    }

    public record SessionStartedData(
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("branch_id") Long branchId,
            @JsonProperty("seat_count") int seatCount,
            @JsonProperty("status") String status) {
    }

    public record MatchResultData(
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("track_id") String trackId,
            @JsonProperty("detection_id") String detectionId,
            @JsonProperty("plate") String plate,
            @JsonProperty("ocr_status") String ocrStatus,
            @JsonProperty("match_status") String matchStatus,
            @JsonProperty("queue_total") int queueTotal,
            @JsonProperty("queue_consumed") int queueConsumed,
            @JsonProperty("confidence") ConfidenceSnapshot confidence) {
    }

    public record ErrorEventData(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message,
            @JsonProperty("fatal") boolean fatal) {
    }

    public record SessionCompleteData(
            @JsonProperty("status") String status,
            @JsonProperty("plate_completed") boolean plateCompleted,
            @JsonProperty("parking_completed") boolean parkingCompleted,
            @JsonProperty("queue_total") int queueTotal,
            @JsonProperty("queue_consumed") int queueConsumed,
            @JsonProperty("matched_count") int matchedCount,
            @JsonProperty("ocr_error_count") int ocrErrorCount,
            @JsonProperty("queue_empty_count") int queueEmptyCount,
            @JsonProperty("duration_ms") Long durationMs,
            @JsonProperty("media_url") String mediaUrl,
            @JsonProperty("timeline_url") String timelineUrl,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage) {
    }

    public record SessionErrorInfo(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message) {
    }

    public record VehicleResultRow(
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("initial_track_id") String initialTrackId,
            @JsonProperty("latest_track_id") String latestTrackId,
            @JsonProperty("entry_order") int entryOrder,
            @JsonProperty("entered_video_time_ms") Long enteredVideoTimeMs,
            @JsonProperty("detection_id") String detectionId,
            @JsonProperty("plate_number") String plateNumber,
            @JsonProperty("ocr_status") String ocrStatus,
            @JsonProperty("match_status") String matchStatus,
            @JsonProperty("parking_status") String parkingStatus,
            @JsonProperty("seat_ids") List<Long> seatIds,
            @JsonProperty("seat_nos") List<String> seatNos,
            @JsonProperty("confidence") ConfidenceSnapshot confidence,
            @JsonProperty("version") int version,
            @JsonProperty("saveable") boolean saveable,
            @JsonProperty("save_block_reason") String saveBlockReason,
            @JsonProperty("saved") boolean saved,
            @JsonProperty("record") ParkingRecordDto record,
            @JsonProperty("saved_plate_number") String savedPlateNumber,
            @JsonProperty("saved_seat_id") Long savedSeatId,
            @JsonProperty("saved_entry_time") LocalDateTime savedEntryTime) {
    }

    public record SessionStatusResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status,
            @JsonProperty("stage") String stage,
            @JsonProperty("branch_id") Long branchId,
            @JsonProperty("floor_id") Long floorId,
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("plate_completed") boolean plateCompleted,
            @JsonProperty("parking_completed") boolean parkingCompleted,
            @JsonProperty("plate_count") int plateCount,
            @JsonProperty("queue_total") int queueTotal,
            @JsonProperty("queue_consumed") int queueConsumed,
            @JsonProperty("matched_count") int matchedCount,
            @JsonProperty("ocr_error_count") int ocrErrorCount,
            @JsonProperty("queue_empty_count") int queueEmptyCount,
            @JsonProperty("processed_frames") int processedFrames,
            @JsonProperty("processed_until_ms") Long processedUntilMs,
            @JsonProperty("last_event_seq") long lastEventSeq,
            @JsonProperty("duration_ms") Long durationMs,
            @JsonProperty("media_url") String mediaUrl,
            @JsonProperty("timeline_url") String timelineUrl,
            @JsonProperty("error") SessionErrorInfo error,
            @JsonProperty("result_rows") List<VehicleResultRow> resultRows) {
    }

    public record TimelineEventRecord(
            @JsonProperty("event_seq") long eventSeq,
            @JsonProperty("type") String type,
            @JsonProperty("video_time_ms") Long videoTimeMs,
            @JsonProperty("data") Object data) {
    }

    public record VehicleDirectSaveRequest(
            @JsonProperty("request_id") String requestId,
            @JsonProperty("expected_version") Integer expectedVersion,
            @JsonProperty("plate_number") String plateNumber,
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("entry_time") LocalDateTime entryTime) {
    }

    public record VehicleDirectSaveResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("version") int version,
            @JsonProperty("record") ParkingRecordDto record) {
    }
}
