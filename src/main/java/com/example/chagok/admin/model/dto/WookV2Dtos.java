package com.example.chagok.admin.model.dto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.JsonNode;

public final class WookV2Dtos {

    private WookV2Dtos() {
    }

    public record SessionAnalysisOptions(
            @JsonProperty("vehicleRetentionSec") double vehicleRetentionSec,
            @JsonProperty("plateFrameStep") int plateFrameStep,
            @JsonProperty("plateLostFrames") int plateLostFrames,
            @JsonProperty("plateMaxOcrRuns") int plateMaxOcrRuns) {
    }

    public record SessionAcceptedResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status,
            @JsonProperty("server_instance_id") String serverInstanceId,
            @JsonProperty("analysisOptions") SessionAnalysisOptions analysisOptions) {
    }

    public record SessionCancelResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("status") String status,
            @JsonProperty("canceled") boolean canceled,
            @JsonProperty("completed_at") LocalDateTime completedAt) {
    }

    public record EventEnvelope(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("event_seq") long eventSeq,
            @JsonProperty("source") String source,
            @JsonProperty("seq") long seq,
            @JsonProperty("type") String type,
            @JsonProperty("video_time_sec") Double videoTimeSec,
            @JsonProperty("data") Object data) {
    }

    public record ContextSeat(
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("canonical_no") String canonicalNo) {
    }

    public record LayoutSeat(
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("canonical_no") String canonicalNo,
            @JsonProperty("polygon") List<List<Double>> polygon) {
    }

    public record ZoneLayout(
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("reference_width") int referenceWidth,
            @JsonProperty("reference_height") int referenceHeight,
            @JsonProperty("seats") List<LayoutSeat> seats) {
    }

    public record ParkingContext(
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("seats") List<ContextSeat> seats,
            @JsonProperty("layout") ZoneLayout layout) {
    }

    public record AnalysisOptions(
            @JsonProperty("track_interval_sec") double trackIntervalSec,
            @JsonProperty("ocr_interval_sec") double ocrIntervalSec,
            @JsonProperty("parking_check_interval_sec") double parkingCheckIntervalSec,
            @JsonProperty("stop_confirm_sec") double stopConfirmSec,
            @JsonProperty("parking_confirm_sec") double parkingConfirmSec) {
    }

    public record PlatePythonAnalysisOptions(
            @JsonProperty("track_interval_sec") double trackIntervalSec,
            @JsonProperty("ocr_interval_sec") double ocrIntervalSec,
            @JsonProperty("parking_check_interval_sec") double parkingCheckIntervalSec,
            @JsonProperty("stop_confirm_sec") double stopConfirmSec,
            @JsonProperty("parking_confirm_sec") double parkingConfirmSec,
            @JsonProperty("plate_frame_step") int plateFrameStep,
            @JsonProperty("plate_lost_frames") int plateLostFrames,
            @JsonProperty("max_ocr_runs") int maxOcrRuns) {
    }

    public record ParkingPythonAnalysisOptions(
            @JsonProperty("track_interval_sec") double trackIntervalSec,
            @JsonProperty("ocr_interval_sec") double ocrIntervalSec,
            @JsonProperty("parking_check_interval_sec") double parkingCheckIntervalSec,
            @JsonProperty("stop_confirm_sec") double stopConfirmSec,
            @JsonProperty("parking_confirm_sec") double parkingConfirmSec,
            @JsonProperty("relink_limit_sec") double relinkLimitSec,
            @JsonProperty("track_buffer_sec") double trackBufferSec) {
    }

    public record ConfidenceSnapshot(
            @JsonProperty("vehicle_detection") Double vehicleDetection,
            @JsonProperty("plate_detection") Double plateDetection,
            @JsonProperty("ocr_vote_agreement") Double ocrVoteAgreement) {
    }

    public record PlateSlotSnapshot(
            @JsonProperty("detection_id") String detectionId,
            @JsonProperty("entry_order") int entryOrder,
            @JsonProperty("plate") String plate,
            @JsonProperty("ocr_status") String ocrStatus,
            @JsonProperty("matched") boolean matched,
            @JsonProperty("matched_analysis_vehicle_id") String matchedAnalysisVehicleId,
            @JsonProperty("video_time_sec") Double videoTimeSec,
            @JsonProperty("confidence") ConfidenceSnapshot confidence) {
    }

    public record VehicleSlotSnapshot(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("entry_order") int entryOrder,
            @JsonProperty("match_order") Integer matchOrder,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("initial_track_id") String initialTrackId,
            @JsonProperty("plate") String plate,
            @JsonProperty("ocr_status") String ocrStatus,
            @JsonProperty("match_status") String matchStatus,
            @JsonProperty("parking_status") String parkingStatus,
            @JsonProperty("seat_ids") List<Long> seatIds,
            @JsonProperty("seat_nos") List<String> seatNos,
            @JsonProperty("version") int version,
            @JsonProperty("latest_version") int latestVersion,
            @JsonProperty("saved_version") Integer savedVersion,
            @JsonProperty("analysis_record_id") Long analysisRecordId,
            @JsonProperty("record_id") Long recordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("save_status") String saveStatus,
            @JsonProperty("save_reason") String saveReason,
            @JsonProperty("video_time_sec") Double videoTimeSec,
            @JsonProperty("confidence") ConfidenceSnapshot confidence) {
    }

    public record ErrorSnapshot(
            @JsonProperty("source") String source,
            @JsonProperty("stage") String stage,
            @JsonProperty("code") String code,
            @JsonProperty("message") String message,
            @JsonProperty("fatal") boolean fatal) {
    }

    public record MetricsSnapshot(
            @JsonProperty("execution") String execution,
            @JsonProperty("parking_engine") String parkingEngine,
            @JsonProperty("persist") boolean persist,
            @JsonProperty("first_event_ms") Double firstEventMs,
            @JsonProperty("first_match_ms") Double firstMatchMs,
            @JsonProperty("first_parking_ms") Double firstParkingMs,
            @JsonProperty("plate_elapsed_ms") Double plateElapsedMs,
            @JsonProperty("parking_elapsed_ms") Double parkingElapsedMs,
            @JsonProperty("analysis_elapsed_ms") Double analysisElapsedMs,
            @JsonProperty("db_total_ms") Double dbTotalMs,
            @JsonProperty("db_write_count") int dbWriteCount,
            @JsonProperty("total_elapsed_ms") Double totalElapsedMs,
            @JsonProperty("python_metrics") Map<String, JsonNode> pythonMetrics) {
    }

    public record SessionStatusResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("server_instance_id") String serverInstanceId,
            @JsonProperty("status") String status,
            @JsonProperty("branch_id") Long branchId,
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("parking_engine") String parkingEngine,
            @JsonProperty("execution") String execution,
            @JsonProperty("persist") boolean persist,
            @JsonProperty("layout_reused") boolean layoutReused,
            @JsonProperty("layout") ZoneLayout layout,
            @JsonProperty("plate_status") String plateStatus,
            @JsonProperty("parking_status") String parkingStatus,
            @JsonProperty("plate_completed") boolean plateCompleted,
            @JsonProperty("parking_completed") boolean parkingCompleted,
            @JsonProperty("plate_queue_size") int plateQueueSize,
            @JsonProperty("vehicle_queue_size") int vehicleQueueSize,
            @JsonProperty("last_event_seq") long lastEventSeq,
            @JsonProperty("started_at") LocalDateTime startedAt,
            @JsonProperty("completed_at") LocalDateTime completedAt,
            @JsonProperty("plates") List<PlateSlotSnapshot> plates,
            @JsonProperty("vehicles") List<VehicleSlotSnapshot> vehicles,
            @JsonProperty("errors") List<ErrorSnapshot> errors,
            @JsonProperty("metrics") MetricsSnapshot metrics,
            @JsonProperty("analysisOptions") SessionAnalysisOptions analysisOptions) {
    }

    public record VehicleSaveRequest(
            @JsonProperty("expected_version") Integer expectedVersion) {
    }

    public record SavedSeatInfo(
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("occupancy_status") OccupancyStatus occupancyStatus) {
    }

    public record VehicleSaveResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("saved_version") int savedVersion,
            @JsonProperty("analysis_record_id") Long analysisRecordId,
            @JsonProperty("record_id") Long recordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("save_status") String saveStatus,
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("seat") SavedSeatInfo seat) {
    }

    public record LinkedParkingRecord(
            @JsonProperty("record_id") Long recordId,
            @JsonProperty("branch_id") Long branchId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("plate_number") String plateNumber,
            @JsonProperty("seat_id") Long seatId,
            @JsonProperty("seat_no") String seatNo,
            @JsonProperty("status") RecordStatus status,
            @JsonProperty("entry_time") LocalDateTime entryTime,
            @JsonProperty("exit_time") LocalDateTime exitTime,
            @JsonProperty("status_changed_at") LocalDateTime statusChangedAt,
            @JsonProperty("fee_amount") Integer feeAmount,
            @JsonProperty("payment_state") PaymentState paymentState,
            @JsonProperty("updated_at") LocalDateTime updatedAt) {
    }

    public record DbAnalysisRecordItem(
            @JsonProperty("analysis_record_id") Long analysisRecordId,
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("branch_id") Long branchId,
            @JsonProperty("zone_id") Long zoneId,
            @JsonProperty("analysis_vehicle_id") String analysisVehicleId,
            @JsonProperty("entry_order") Integer entryOrder,
            @JsonProperty("initial_track_id") String initialTrackId,
            @JsonProperty("plate_number") String plateNumber,
            @JsonProperty("ocr_status") String ocrStatus,
            @JsonProperty("match_status") String matchStatus,
            @JsonProperty("parking_status") String parkingStatus,
            @JsonProperty("seat_ids") List<Long> seatIds,
            @JsonProperty("seat_nos") List<String> seatNos,
            @JsonProperty("latest_version") Integer latestVersion,
            @JsonProperty("save_status") String saveStatus,
            @JsonProperty("save_reason") String saveReason,
            @JsonProperty("save_error") String saveError,
            @JsonProperty("video_time_sec") Double videoTimeSec,
            @JsonProperty("record_id") Long recordId,
            @JsonProperty("vehicle_id") Long vehicleId,
            @JsonProperty("created_at") LocalDateTime createdAt,
            @JsonProperty("updated_at") LocalDateTime updatedAt,
            @JsonProperty("parking_record") LinkedParkingRecord parkingRecord,
            @JsonProperty("confidence") ConfidenceSnapshot confidence) {
    }

    public record SessionRecordsResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("total_count") int totalCount,
            @JsonProperty("parking_record_count") int parkingRecordCount,
            @JsonProperty("log_only_count") int logOnlyCount,
            @JsonProperty("failed_count") int failedCount,
            @JsonProperty("records") List<DbAnalysisRecordItem> records) {
    }

    public record PersistOutcome(
            Long analysisRecordId,
            Long recordId,
            Long vehicleId,
            String saveStatus,
            String reason) {
    }

    public record OperationalSaveOutcome(
            Long analysisRecordId,
            Long recordId,
            Long vehicleId,
            String saveStatus,
            Long zoneId,
            Long seatId,
            String seatNo,
            OccupancyStatus occupancyStatus) {
    }
}
