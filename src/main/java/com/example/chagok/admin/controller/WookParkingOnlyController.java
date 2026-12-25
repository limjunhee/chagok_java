package com.example.chagok.admin.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.ErrorInfo;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SeatListResponse;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SessionStatusResponse;
import com.example.chagok.admin.service.WookParkingOnlyApiException;
import com.example.chagok.admin.service.WookParkingOnlyService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/wook-parking-only")
public class WookParkingOnlyController {

    private final WookParkingOnlyService wookParkingOnlyService;

    @GetMapping(path = "/floors", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<FloorDto>> getFloors(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("branchId") Long branchId) {
        return ResponseEntity.ok(wookParkingOnlyService.getFloors(loginUser, branchId));
    }

    @GetMapping(path = "/zones", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<ZoneDto>> getZones(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("branchId") Long branchId,
            @RequestParam("floorId") Long floorId) {
        return ResponseEntity.ok(wookParkingOnlyService.getZones(loginUser, branchId, floorId));
    }

    @GetMapping(path = "/seats", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SeatListResponse> getSeats(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("branchId") Long branchId,
            @RequestParam("floorId") Long floorId,
            @RequestParam("zoneId") Long zoneId) {
        return ResponseEntity.ok(wookParkingOnlyService.getSeats(loginUser, branchId, floorId, zoneId));
    }

    @PostMapping(
            path = "/sessions",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionAcceptedResponse> createSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("branchId") Long branchId,
            @RequestParam("floorId") Long floorId,
            @RequestParam("zoneId") Long zoneId,
            @RequestParam(name = "parkingEngine", defaultValue = "geometry") String parkingEngine,
            @RequestParam(name = "parkingVideo", required = false) MultipartFile parkingVideo,
            @RequestParam(name = "vehicleRetentionSec", required = false) String vehicleRetentionSec) {
        SessionAcceptedResponse accepted = wookParkingOnlyService.createSession(
                loginUser, branchId, floorId, zoneId, parkingEngine, parkingVideo, vehicleRetentionSec);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(path = "/sessions/latest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getLatestSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "branchId", required = false) Long branchId) {
        return wookParkingOnlyService.getLatestSession(loginUser, branchId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(path = "/sessions/{sessionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookParkingOnlyService.getSession(loginUser, sessionId));
    }

    @PostMapping(
            path = "/sessions/{sessionId}/results/{analysisVehicleId}/save",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ParkingRecordDto> saveResult(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @PathVariable("analysisVehicleId") String analysisVehicleId,
            @RequestBody ParkingRecordDto request) {
        return ResponseEntity.ok(
                wookParkingOnlyService.saveResult(loginUser, sessionId, analysisVehicleId, request));
    }

    @ExceptionHandler(WookParkingOnlyApiException.class)
    public ResponseEntity<ErrorInfo> handleApiException(WookParkingOnlyApiException e) {
        return ResponseEntity.status(e.getStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorInfo(e.getCode(), e.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorInfo> handleResponseStatus(ResponseStatusException e) {
        HttpStatus status = HttpStatus.valueOf(e.getStatusCode().value());
        String message = e.getReason() != null ? e.getReason() : status.getReasonPhrase();
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorInfo(status.name(), message));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorInfo> handleMissingParam(MissingServletRequestParameterException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorInfo("INVALID_REQUEST", e.getParameterName() + " 값이 필요합니다."));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorInfo> handleMissingPart(MissingServletRequestPartException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorInfo("INVALID_REQUEST", e.getRequestPartName() + " 파일이 필요합니다."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorInfo> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorInfo("INVALID_REQUEST", e.getName() + " 값의 형식이 올바르지 않습니다."));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorInfo> handleNotReadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorInfo("INVALID_REQUEST", "요청 본문(JSON) 형식이 올바르지 않습니다."));
    }
}
