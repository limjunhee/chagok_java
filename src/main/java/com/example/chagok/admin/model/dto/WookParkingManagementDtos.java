package com.example.chagok.admin.model.dto;

import java.time.OffsetDateTime;
import java.util.List;

import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatType;

public final class WookParkingManagementDtos {

    private WookParkingManagementDtos() {
    }

    public record FloorItem(
            Long floorId,
            String floorName,
            Integer floorOrder,
            FloorType floorType,
            String description,
            boolean active) {
    }

    public record FloorListResponse(List<FloorItem> items) {
    }

    public record CreateFloorRequest(
            String requestId,
            String floorName,
            Integer floorOrder,
            FloorType floorType,
            String description) {
    }

    public record ZoneItem(
            Long zoneId,
            Long floorId,
            String zoneName,
            String description,
            boolean active) {
    }

    public record ZoneListResponse(List<ZoneItem> items) {
    }

    public record CreateZoneRequest(
            String requestId,
            String zoneName,
            String description) {
    }

    public record OpenRecordSummary(
            Long recordId,
            String plateNumber,
            OffsetDateTime entryTime) {
    }

    public record LayoutSeatItem(
            Long seatId,
            String seatNo,
            SeatType seatType,
            boolean active,
            OccupancyStatus occupancyStatus,
            List<List<Double>> polygon,
            OpenRecordSummary openRecordSummary,
            Double confidence) {
    }

    public record ZoneLayoutResponse(
            Long zoneId,
            Long floorId,
            long revision,
            Integer referenceWidth,
            Integer referenceHeight,
            List<LayoutSeatItem> seats) {
    }

    public record ImageSize(int width, int height) {
    }

    public record DetectedSeatItem(
            String detectedId,
            String seatNo,
            String row,
            List<List<Double>> polygon,
            String occupancyStatus,
            Double confidence) {
        public DetectedSeatItem(String detectedId, String seatNo, String row,
                List<List<Double>> polygon, String occupancyStatus) {
            this(detectedId, seatNo, row, polygon, occupancyStatus, null);
        }
    }

    public record DiffEntry(
            String detectedId,
            Long existingSeatId,
            String seatNo) {
    }

    public record LayoutDiff(
            List<DiffEntry> added,
            List<DiffEntry> retained,
            List<DiffEntry> removed) {
    }

    public record SeatConflict(
            Long seatId,
            Long recordId,
            String plateNumber,
            String reason) {
    }

    public record PhotoAnalysisResponse(
            String analysisId,
            Long zoneId,
            long baseRevision,
            boolean isLatest,
            OffsetDateTime expiresAt,
            ImageSize imageSize,
            List<DetectedSeatItem> seats,
            LayoutDiff diff,
            List<SeatConflict> conflicts,
            boolean mappingRequiresReview) {
    }

    public record SeatMappingInput(
            String detectedId,
            Long existingSeatId) {
    }

    public record ReplaceLayoutRequest(
            String requestId,
            String analysisId,
            Long expectedRevision,
            List<SeatMappingInput> mappings) {
    }

    public record ReplaceLayoutResponse(
            Long zoneId,
            long revision,
            int addedCount,
            int retainedCount,
            int retiredCount,
            List<LayoutSeatItem> seats) {
    }

    public record ForceExitRequest(
            String requestId,
            Long recordId,
            String reason) {
    }

    public record ForceExitResponse(
            Long auditId,
            Long recordId,
            Long vehicleId,
            Long seatId,
            String status,
            OffsetDateTime exitTime,
            String seatOccupancyStatus) {
    }

    public record ParkingHistoryItem(
            Long recordId,
            Long vehicleId,
            String plateNumber,
            String branchName,
            String floorName,
            String zoneName,
            String seatNo,
            OffsetDateTime entryTime,
            OffsetDateTime exitTime,
            OffsetDateTime eventAt,
            Long durationSeconds,
            RecordStatus status,
            String exitType,
            String forcedExitAdminName,
            String forcedExitReason,
            OffsetDateTime forcedExitAt) {
    }

    public record ParkingHistoryPageResponse(
            List<ParkingHistoryItem> items,
            int page,
            int size,
            long totalElements,
            int totalPages) {
    }
}
