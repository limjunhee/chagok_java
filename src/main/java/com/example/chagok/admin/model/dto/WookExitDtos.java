package com.example.chagok.admin.model.dto;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.JsonNode;

public final class WookExitDtos {

    private WookExitDtos() {
    }

    public record SessionAcceptedResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status) {
    }

    public record SessionCancelResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status) {
    }

    public record ExitContextSeat(
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("polygon") List<List<Double>> polygon,
            @JsonProperty("occupancy_status") String occupancyStatus,
            @JsonProperty("parking_record_id") Long parkingRecordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("plate") String plate,
            @JsonProperty("record_status") String recordStatus) {
    }

    public record ExitContext(
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("reference_width") int referenceWidth,
            @JsonProperty("reference_height") int referenceHeight,
            @JsonProperty("seats") List<ExitContextSeat> seats) {
    }

    public record ReactEventEnvelope(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("event_seq") long eventSeq,
            @JsonProperty("type") String type,
            @JsonProperty("video_time_ms") Long videoTimeMs,
            @JsonProperty("data") Object data) {
    }

    public record TimelineEventRecord(
            @JsonProperty("event_seq") long eventSeq,
            @JsonProperty("type") String type,
            @JsonProperty("video_time_ms") Long videoTimeMs,
            @JsonProperty("data") Object data) {
    }

    public record SessionErrorInfo(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message) {
    }

    public record SessionProgressInfo(
            @JsonProperty("processed_frames") int processedFrames,
            @JsonProperty("total_frames") Integer totalFrames,
            @JsonProperty("processed_until_ms") Long processedUntilMs,
            @JsonProperty("duration_ms") Long durationMs,
            @JsonProperty("last_event_seq") long lastEventSeq) {
    }

    public record VehicleAnalysisResult(
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("track_id") String trackId,
            @JsonProperty("parking_record_id") Long parkingRecordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("plate") String plate,
            @JsonProperty("original_seat_id") Long originalSeatId,
            @JsonProperty("original_seat_no") String originalSeatNo,
            @JsonProperty("analysis_status") String analysisStatus,
            @JsonProperty("observed") Boolean observed,
            @JsonProperty("departed") boolean departed,
            @JsonProperty("detected_video_time_ms") Long detectedVideoTimeMs,
            @JsonProperty("disappeared") boolean disappeared,
            @JsonProperty("disappeared_video_time_ms") Long disappearedVideoTimeMs,
            @JsonProperty("confidence") JsonNode confidence,
            @JsonProperty("apply_event_id") String applyEventId,
            @JsonProperty("apply_status") String applyStatus,
            @JsonProperty("apply_version") Integer applyVersion) {
    }

    public record ApplyLogItem(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("version") int version,
            @JsonProperty("apply_status") String applyStatus,
            @JsonProperty("can_undo") boolean canUndo,
            @JsonProperty("undo_block_reason") String undoBlockReason,
            @JsonProperty("parking_record_id") Long parkingRecordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("plate") String plate,
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("track_id") String trackId,
            @JsonProperty("source_seq") long sourceSeq,
            @JsonProperty("detected_video_time_ms") Long detectedVideoTimeMs,
            @JsonProperty("confidence") JsonNode confidence,
            @JsonProperty("before_record_status") String beforeRecordStatus,
            @JsonProperty("after_record_status") String afterRecordStatus,
            @JsonProperty("before_seat_occupancy") String beforeSeatOccupancy,
            @JsonProperty("after_seat_occupancy") String afterSeatOccupancy,
            @JsonProperty("before_vehicle_seat_id") Long beforeVehicleSeatId,
            @JsonProperty("after_vehicle_seat_id") Long afterVehicleSeatId,
            @JsonProperty("applied_at") OffsetDateTime appliedAt,
            @JsonProperty("undone_at") OffsetDateTime undoneAt,
            @JsonProperty("failure_code") String failureCode,
            @JsonProperty("failure_reason") String failureReason) {
    }

    public record SessionStatusResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status,
            @JsonProperty("branch_id") Long branchId,
            @JsonProperty("floor_id") Long floorId,
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("zone_name") String zoneName,
            @JsonProperty("media_url") String mediaUrl,
            @JsonProperty("timeline_url") String timelineUrl,
            @JsonProperty("initial_snapshot") ExitContext initialSnapshot,
            @JsonProperty("progress") SessionProgressInfo progress,
            @JsonProperty("vehicles") List<VehicleAnalysisResult> vehicles,
            @JsonProperty("apply_logs") List<ApplyLogItem> applyLogs,
            @JsonProperty("error") SessionErrorInfo error) {
    }

    public record SeatStateSavedEventData(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("version") int version,
            @JsonProperty("apply_status") String applyStatus,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("track_id") String trackId,
            @JsonProperty("parking_record_id") Long parkingRecordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("plate") String plate,
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("record_status") String recordStatus,
            @JsonProperty("seat_occupancy_status") String seatOccupancyStatus,
            @JsonProperty("vehicle_seat_id") Long vehicleSeatId,
            @JsonProperty("exit_time") OffsetDateTime exitTime,
            @JsonProperty("detected_video_time_ms") Long detectedVideoTimeMs,
            @JsonProperty("applied_at") OffsetDateTime appliedAt) {
    }

    public record SeatStateSaveFailedEventData(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("track_id") String trackId,
            @JsonProperty("parking_record_id") Long parkingRecordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("code") String code,
            @JsonProperty("message") String message) {
    }

    public record ErrorEventData(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message,
            @JsonProperty("fatal") boolean fatal) {
    }

    public record CompleteEventData(
            @JsonProperty("status") String status,
            @JsonProperty("processed_frames") int processedFrames,
            @JsonProperty("processed_until_ms") Long processedUntilMs,
            @JsonProperty("duration_ms") Long durationMs,
            @JsonProperty("applied_count") int appliedCount,
            @JsonProperty("failed_apply_count") int failedApplyCount,
            @JsonProperty("media_url") String mediaUrl,
            @JsonProperty("timeline_url") String timelineUrl,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage) {
    }

    public record UndoRequest(
            @JsonProperty("request_id") String requestId,
            @JsonProperty("expected_version") Integer expectedVersion) {
    }

    public record RestoredDbState(
            @JsonProperty("parking_record_id") Long parkingRecordId,
            @JsonProperty("record_status") String recordStatus,
            @JsonProperty("exit_time") OffsetDateTime exitTime,
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("seat_occupancy_status") String seatOccupancyStatus,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("plate") String plate,
            @JsonProperty("vehicle_seat_id") Long vehicleSeatId) {
    }

    public record UndoResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("event_id") String eventId,
            @JsonProperty("version") int version,
            @JsonProperty("apply_status") String applyStatus,
            @JsonProperty("undone_at") OffsetDateTime undoneAt,
            @JsonProperty("restored_state") RestoredDbState restoredState) {
    }

    public record SeatUndoSavedEventData(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("version") int version,
            @JsonProperty("apply_status") String applyStatus,
            @JsonProperty("undone_at") OffsetDateTime undoneAt,
            @JsonProperty("restored_state") RestoredDbState restoredState) {
    }
}
