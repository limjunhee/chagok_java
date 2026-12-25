package com.example.chagok.admin.model.dto;

import java.time.LocalDateTime;
import java.util.List;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.parking_seat.model.dto.SeatDto;
import com.fasterxml.jackson.annotation.JsonProperty;

public final class WookParkingOnlyDtos {

    private WookParkingOnlyDtos() {
    }

    public record SeatListResponse(
            List<SeatDto> seats,
            List<Long> occupiedSeatIds,
            List<ParkingRecordDto> occupiedRecords) {
    }

    public record ParkingOnlyAnalysisOptions(
            double vehicleRetentionSec) {
    }

    public record PythonParkingOnlyOptions(
            @JsonProperty("track_interval_sec") double trackIntervalSec,
            @JsonProperty("ocr_interval_sec") double ocrIntervalSec,
            @JsonProperty("parking_check_interval_sec") double parkingCheckIntervalSec,
            @JsonProperty("stop_confirm_sec") double stopConfirmSec,
            @JsonProperty("parking_confirm_sec") double parkingConfirmSec,
            @JsonProperty("relink_limit_sec") double relinkLimitSec,
            @JsonProperty("track_buffer_sec") double trackBufferSec) {
    }

    public record SessionAcceptedResponse(
            String sessionId,
            String status,
            ParkingOnlyAnalysisOptions analysisOptions) {
    }

    public record ErrorInfo(
            String code,
            String message) {
    }

    public record AnalysisLogItem(
            long seq,
            String type,
            String stage,
            String message,
            Integer progress,
            Double videoTimeSec,
            LocalDateTime timestamp) {
    }

    public record AnalysisResultItem(
            String analysisVehicleId,
            Long seatId,
            String seatNo,
            String parkingStatus,
            boolean saveBlocked,
            String saveBlockReason,
            ParkingRecordDto record,
            Double videoTimeSec) {
    }

    public record SessionStatusResponse(
            String sessionId,
            Long branchId,
            Long floorId,
            Long zoneId,
            String parkingEngine,
            String status,
            String stage,
            String message,
            Integer progress,
            ParkingOnlyAnalysisOptions analysisOptions,
            List<AnalysisLogItem> analysisLogs,
            List<AnalysisResultItem> results,
            ErrorInfo error) {
    }
}
