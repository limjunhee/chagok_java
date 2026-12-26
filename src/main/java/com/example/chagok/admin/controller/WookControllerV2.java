package com.example.chagok.admin.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.dto.WookV2Dtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionRecordsResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookV2Dtos.VehicleSaveRequest;
import com.example.chagok.admin.model.dto.WookV2Dtos.VehicleSaveResponse;
import com.example.chagok.admin.service.WookServiceV2;
import com.example.chagok.admin.service.WookV2ApiException;
import com.example.chagok.config.error.ApiErrorResponse;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/wook-analysis/v2")
public class WookControllerV2 {

    private final WookServiceV2 wookServiceV2;

    @PostMapping(
            path = "/sessions",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionAcceptedResponse> createSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("plateVideo") MultipartFile plateVideo,
            @RequestParam("parkingVideo") MultipartFile parkingVideo,
            @RequestParam("zoneId") Long zoneId,
            @RequestParam(name = "parkingEngine", defaultValue = "geometry") String parkingEngine,
            @RequestParam(name = "execution", defaultValue = "parallel") String execution,
            @RequestParam(name = "persist", defaultValue = "false") boolean persist,
            @RequestParam(name = "vehicleRetentionSec", required = false) String vehicleRetentionSec,
            @RequestParam(name = "plateFrameStep", required = false) String plateFrameStep,
            @RequestParam(name = "plateLostFrames", required = false) String plateLostFrames,
            @RequestParam(name = "plateMaxOcrRuns", required = false) String plateMaxOcrRuns) {
        SessionAcceptedResponse accepted = wookServiceV2.createSession(
                loginUser,
                plateVideo,
                parkingVideo,
                zoneId,
                parkingEngine,
                execution,
                persist,
                vehicleRetentionSec,
                plateFrameStep,
                plateLostFrames,
                plateMaxOcrRuns);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(path = "/sessions/latest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getLatestSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "branchId", required = false) Long branchId) {
        return wookServiceV2.getLatestSession(loginUser, branchId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(path = "/sessions/{sessionId}/events")
    public ResponseEntity<ApiErrorResponse> streamEvents(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "after", defaultValue = "0") long after,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookServiceV2.streamEvents(loginUser, sessionId, after, response);
            return null;
        } catch (WookV2ApiException failure) {
            return buildV2Error(failure, request);
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApiErrorResponse(status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @GetMapping(path = "/sessions/{sessionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookServiceV2.getSessionStatus(loginUser, sessionId));
    }

    @GetMapping(path = "/sessions/{sessionId}/records", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionRecordsResponse> getSessionRecords(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookServiceV2.getSessionRecords(loginUser, sessionId));
    }

    @PostMapping(
            path = "/sessions/{sessionId}/vehicles/{analysisVehicleId}/save",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<VehicleSaveResponse> saveVehicle(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @PathVariable("analysisVehicleId") String analysisVehicleId,
            @RequestBody VehicleSaveRequest request) {
        return ResponseEntity.ok(wookServiceV2.saveVehicle(loginUser, sessionId, analysisVehicleId, request));
    }

    @PostMapping(
            path = "/sessions/{sessionId}/cancel",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionCancelResponse> cancelSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookServiceV2.cancelSession(loginUser, sessionId));
    }

    @ExceptionHandler(WookV2ApiException.class)
    public ResponseEntity<ApiErrorResponse> handleV2ApiException(
            WookV2ApiException failure, HttpServletRequest request) {
        return buildV2Error(failure, request);
    }

    private ResponseEntity<ApiErrorResponse> buildV2Error(
            WookV2ApiException failure, HttpServletRequest request) {
        HttpStatus status = failure.getStatus();
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ApiErrorResponse(
                        status.value(),
                        status.name(),
                        failure.getMessage(),
                        request.getRequestURI(),
                        failure.getCode(),
                        failure.getSessionId(),
                        failure.getDetails()));
    }
}
