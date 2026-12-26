package com.example.chagok.admin.controller;

import java.time.LocalDate;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.format.annotation.DateTimeFormat;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.ErrorBody;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.CreateFloorRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.CreateZoneRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.FloorListResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ForceExitRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ForceExitResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ParkingHistoryPageResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.PhotoAnalysisResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ZoneLayoutResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ZoneListResponse;
import com.example.chagok.admin.service.WookAdminApiException;
import com.example.chagok.admin.service.WookForceExitService;
import com.example.chagok.admin.service.WookParkingFloorService;
import com.example.chagok.admin.service.WookParkingHistoryService;
import com.example.chagok.admin.service.WookSeatPhotoReplacementService;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/wook-parking")
public class WookParkingManagementController {

    private final WookParkingFloorService floorService;
    private final WookSeatPhotoReplacementService photoReplacementService;
    private final WookForceExitService forceExitService;
    private final WookParkingHistoryService historyService;

    @GetMapping(path = "/floors", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FloorListResponse> getFloors(@AuthenticationPrincipal LoginUser loginUser) {
        return ResponseEntity.ok(floorService.getFloors(loginUser));
    }

    @PostMapping(
            path = "/floors",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FloorDto> createFloor(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestBody CreateFloorRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(floorService.createFloor(loginUser, request));
    }

    @GetMapping(path = "/floors/{floorId}/zones", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ZoneListResponse> getZones(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("floorId") Long floorId) {
        return ResponseEntity.ok(floorService.getZones(loginUser, floorId));
    }

    @PostMapping(
            path = "/floors/{floorId}/zones",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ZoneDto> createZone(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("floorId") Long floorId,
            @RequestBody CreateZoneRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(floorService.createZone(loginUser, floorId, request));
    }

    @GetMapping(path = "/zones/{zoneId}/layout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ZoneLayoutResponse> getZoneLayout(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("zoneId") Long zoneId) {
        return ResponseEntity.ok(photoReplacementService.getZoneLayout(loginUser, zoneId));
    }

    @PostMapping(
            path = "/zones/{zoneId}/photo-analyses",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PhotoAnalysisResponse> analyzeZonePhoto(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("zoneId") Long zoneId,
            @RequestParam(name = "file", required = false) MultipartFile file,
            @RequestParam("requestId") String requestId,
            @RequestParam("expectedRevision") Long expectedRevision) {
        return ResponseEntity.ok(photoReplacementService.analyzeZonePhoto(
                loginUser, zoneId, file, requestId, expectedRevision));
    }

    @PutMapping(
            path = "/zones/{zoneId}/layout",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReplaceLayoutResponse> replaceZoneLayout(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("zoneId") Long zoneId,
            @RequestBody ReplaceLayoutRequest request) {
        return ResponseEntity.ok(photoReplacementService.replaceZoneLayout(loginUser, zoneId, request));
    }

    @PostMapping(
            path = "/seats/{seatId}/force-exit",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ForceExitResponse> forceExit(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("seatId") Long seatId,
            @RequestBody ForceExitRequest request) {
        return ResponseEntity.ok(forceExitService.forceExit(loginUser, seatId, request));
    }

    @GetMapping(path = "/history", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ParkingHistoryPageResponse> getHistory(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "floorId", required = false) Long floorId,
            @RequestParam(name = "zoneId", required = false) Long zoneId,
            @RequestParam(name = "status", required = false) RecordStatus status,
            @RequestParam(name = "forcedOnly", defaultValue = "false") boolean forcedOnly,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok(historyService.getHistory(
                loginUser, from, to, keyword, floorId, zoneId, status, forcedOnly, page, size));
    }

    @ExceptionHandler(WookAdminApiException.class)
    public ResponseEntity<ErrorBody> handleApiException(WookAdminApiException e) {
        return ResponseEntity.status(e.getStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody(e.getCode(), e.getMessage(), e.getDetails()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorBody> handleResponseStatus(ResponseStatusException e) {
        HttpStatus status = HttpStatus.valueOf(e.getStatusCode().value());
        String message = e.getReason() != null ? e.getReason() : status.getReasonPhrase();
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody(status.name(), message, null));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorBody> handleMissingParam(MissingServletRequestParameterException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("INVALID_REQUEST", e.getParameterName() + " 값이 필요합니다.", null));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorBody> handleMissingPart(MissingServletRequestPartException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("INVALID_REQUEST", e.getRequestPartName() + " 파일이 필요합니다.", null));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorBody> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("INVALID_REQUEST", e.getName() + " 값의 형식이 올바르지 않습니다.", null));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorBody> handleNotReadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("INVALID_REQUEST", "요청 본문(JSON) 형식이 올바르지 않습니다.", null));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorBody> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("FILE_TOO_LARGE", "업로드 가능한 파일 크기를 초과했습니다.", null));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorBody> handleDataIntegrity(DataIntegrityViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("CONFLICT", "동시 요청 또는 데이터 제약 충돌이 발생했습니다.", null));
    }
}
