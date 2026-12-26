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
import com.example.chagok.admin.model.dto.WookExitDtos.ApplyLogItem;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.SessionStatusResponse;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoRequest;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoResponse;
import com.example.chagok.admin.service.WookExitException;
import com.example.chagok.admin.service.WookExitService;
import com.example.chagok.config.error.ApiErrorResponse;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping(WookExitService.BASE_PATH)
public class WookExitController {

    private final WookExitService wookExitService;

    @PostMapping(
            path = "/sessions",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionAcceptedResponse> createSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("zoneId") Long zoneId,
            @RequestParam("file") MultipartFile file) {
        SessionAcceptedResponse accepted = wookExitService.createSession(loginUser, zoneId, file);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(path = "/sessions/latest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getLatestSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "branchId", required = false) Long branchId) {
        return wookExitService.getLatestSession(loginUser, branchId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(path = "/sessions/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getSessionStatus(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId) {
        return ResponseEntity.ok(wookExitService.getSessionStatus(loginUser, sessionId));
    }

    @GetMapping(path = "/sessions/{id}/events")
    public ResponseEntity<ApiErrorResponse> streamEvents(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            @RequestParam(name = "after_seq", defaultValue = "0") long afterSeq,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookExitService.streamEvents(loginUser, sessionId, afterSeq, response);
            return null;
        } catch (WookExitException failure) {
            return buildExitError(failure, request);
        } catch (ResponseStatusException failure) {
            return buildStatusError(failure, request);
        }
    }

    @RequestMapping(
            path = "/sessions/{id}/media",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<ApiErrorResponse> streamMedia(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            boolean headOnly = "HEAD".equalsIgnoreCase(request.getMethod());
            wookExitService.streamMedia(loginUser, sessionId, rangeHeader, headOnly, request, response);
            return null;
        } catch (WookExitException failure) {
            return buildExitError(failure, request);
        } catch (ResponseStatusException failure) {
            return buildStatusError(failure, request);
        }
    }

    @GetMapping(path = "/sessions/{id}/timeline")
    public ResponseEntity<ApiErrorResponse> streamTimeline(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookExitService.streamTimeline(loginUser, sessionId, response);
            return null;
        } catch (WookExitException failure) {
            return buildExitError(failure, request);
        } catch (ResponseStatusException failure) {
            return buildStatusError(failure, request);
        }
    }

    @PostMapping(
            path = "/sessions/{id}/vehicles/{recordId}/save",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApplyLogItem> saveVehicleDeparture(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            @PathVariable("recordId") Long recordId) {
        return ResponseEntity.ok(wookExitService.saveVehicleDeparture(loginUser, sessionId, recordId));
    }

    @PostMapping(
            path = "/sessions/{id}/events/{eventId}/undo",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<UndoResponse> undoEvent(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            @PathVariable("eventId") String eventId,
            @RequestBody UndoRequest request) {
        return ResponseEntity.ok(wookExitService.undoEvent(loginUser, sessionId, eventId, request));
    }

    @PostMapping(
            path = "/sessions/{id}/cancel",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionCancelResponse> cancelSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId) {
        return ResponseEntity.ok(wookExitService.cancelSession(loginUser, sessionId));
    }

    @PostMapping(
            path = "/sessions/{id}/exports",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ExportAcceptedResponse> createExport(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId) {
        ExportAcceptedResponse accepted = wookExitService.createExport(loginUser, sessionId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(
            path = "/sessions/{id}/exports/{exportId}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ExportStatusResponse> getExportStatus(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            @PathVariable("exportId") String exportId) {
        return ResponseEntity.ok(wookExitService.getExportStatus(loginUser, sessionId, exportId));
    }

    @GetMapping(path = "/sessions/{id}/exports/{exportId}/download")
    public ResponseEntity<ApiErrorResponse> downloadExport(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("id") String sessionId,
            @PathVariable("exportId") String exportId,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            wookExitService.downloadExport(loginUser, sessionId, exportId, response);
            return null;
        } catch (WookExitException failure) {
            return buildExitError(failure, request);
        } catch (ResponseStatusException failure) {
            return buildStatusError(failure, request);
        }
    }

    @ExceptionHandler(WookExitException.class)
    public ResponseEntity<ApiErrorResponse> handleExitException(
            WookExitException failure, HttpServletRequest request) {
        return buildExitError(failure, request);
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

    private ResponseEntity<ApiErrorResponse> buildExitError(
            WookExitException failure, HttpServletRequest request) {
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

    private ResponseEntity<ApiErrorResponse> buildStatusError(
            ResponseStatusException failure, HttpServletRequest request) {
        HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ApiErrorResponse(
                        status.value(),
                        status.name(),
                        failure.getReason(),
                        request.getRequestURI()));
    }
}
