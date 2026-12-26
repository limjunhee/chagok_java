package com.example.chagok.admin.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportAcceptedResponse;
import com.example.chagok.admin.model.dto.WookAnalysisVideoExportDtos.ExportStatusResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.VehicleDirectSaveRequest;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.VehicleDirectSaveResponse;
import com.example.chagok.admin.service.WookLiveAnalysisException;
import com.example.chagok.admin.service.WookLiveAnalysisService;
import com.example.chagok.config.error.ApiErrorResponse;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping(WookLiveAnalysisService.BASE_PATH)
public class WookLiveAnalysisController {

    private final WookLiveAnalysisService wookLiveAnalysisService;

    @PostMapping(
            path = "/sessions",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionAcceptedResponse> createSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("plateVideo") MultipartFile plateVideo,
            @RequestParam("parkingVideo") MultipartFile parkingVideo,
            @RequestParam("zoneId") Long zoneId) {
        SessionAcceptedResponse accepted = wookLiveAnalysisService.createSession(
                loginUser, plateVideo, parkingVideo, zoneId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(path = "/sessions/latest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getLatestSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "branchId", required = false) Long branchId) {
        return wookLiveAnalysisService.getLatestSession(loginUser, branchId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(path = "/sessions/{sessionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getSessionStatus(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookLiveAnalysisService.getSessionStatus(loginUser, sessionId));
    }

    @GetMapping(path = "/sessions/{sessionId}/events")
    public ResponseEntity<ApiErrorResponse> streamEvents(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "after_seq", defaultValue = "0") long afterSeq,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookLiveAnalysisService.streamEvents(loginUser, sessionId, afterSeq, response);
            return null;
        } catch (WookLiveAnalysisException failure) {
            return buildLiveError(failure, request);
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApiErrorResponse(
                            status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @RequestMapping(
            path = "/sessions/{sessionId}/media/parking",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<ApiErrorResponse> streamParkingMedia(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            boolean headOnly = "HEAD".equalsIgnoreCase(request.getMethod());
            wookLiveAnalysisService.streamParkingMedia(
                    loginUser, sessionId, rangeHeader, headOnly, request, response);
            return null;
        } catch (WookLiveAnalysisException failure) {
            return buildLiveError(failure, request);
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApiErrorResponse(
                            status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @GetMapping(path = "/sessions/{sessionId}/timeline")
    public ResponseEntity<ApiErrorResponse> streamTimeline(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookLiveAnalysisService.streamTimeline(loginUser, sessionId, response);
            return null;
        } catch (WookLiveAnalysisException failure) {
            return buildLiveError(failure, request);
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApiErrorResponse(
                            status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @PostMapping(
            path = "/sessions/{sessionId}/vehicles/{analysisVehicleId}/save",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<VehicleDirectSaveResponse> saveVehicle(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @PathVariable("analysisVehicleId") String analysisVehicleId,
            @RequestBody VehicleDirectSaveRequest request) {
        return ResponseEntity.ok(wookLiveAnalysisService.saveVehicle(
                loginUser, sessionId, analysisVehicleId, request));
    }

    @PostMapping(
            path = "/sessions/{sessionId}/cancel",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionCancelResponse> cancelSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookLiveAnalysisService.cancelSession(loginUser, sessionId));
    }

    @PostMapping(
            path = "/sessions/{sessionId}/exports",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ExportAcceptedResponse> createExport(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        ExportAcceptedResponse accepted = wookLiveAnalysisService.createExport(loginUser, sessionId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(
            path = "/sessions/{sessionId}/exports/{exportId}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ExportStatusResponse> getExportStatus(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @PathVariable("exportId") String exportId) {
        return ResponseEntity.ok(wookLiveAnalysisService.getExportStatus(loginUser, sessionId, exportId));
    }

    @GetMapping(path = "/sessions/{sessionId}/exports/{exportId}/download")
    public ResponseEntity<ApiErrorResponse> downloadExport(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @PathVariable("exportId") String exportId,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookLiveAnalysisService.downloadExport(loginUser, sessionId, exportId, response);
            return null;
        } catch (WookLiveAnalysisException failure) {
            return buildLiveError(failure, request);
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApiErrorResponse(
                            status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @ExceptionHandler(WookLiveAnalysisException.class)
    public ResponseEntity<ApiErrorResponse> handleLiveAnalysisException(
            WookLiveAnalysisException failure, HttpServletRequest request) {
        return buildLiveError(failure, request);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingPart(
            MissingServletRequestPartException failure, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ApiErrorResponse(
                        HttpStatus.BAD_REQUEST.value(),
                        HttpStatus.BAD_REQUEST.name(),
                        failure.getRequestPartName() + " 파일이 필요합니다.",
                        request.getRequestURI(),
                        "MISSING_REQUEST_PART",
                        null,
                        null));
    }

    private ResponseEntity<ApiErrorResponse> buildLiveError(
            WookLiveAnalysisException failure, HttpServletRequest request) {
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
