package com.example.chagok.nagagi.controller;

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

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.nagagi.NagagiException;
import com.example.chagok.nagagi.dto.NagagiDtos.AdminExitRequest;
import com.example.chagok.nagagi.dto.NagagiDtos.DetectionItem;
import com.example.chagok.nagagi.dto.NagagiDtos.NagagiErrorResponse;
import com.example.chagok.nagagi.dto.NagagiDtos.SessionAcceptedResponse;
import com.example.chagok.nagagi.dto.NagagiDtos.SessionCancelResponse;
import com.example.chagok.nagagi.dto.NagagiDtos.SessionDetailResponse;
import com.example.chagok.nagagi.service.NagagiSessionService;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping(NagagiSessionService.BASE_PATH)
public class NagagiController {

    private final NagagiSessionService sessionService;

    @PostMapping(
            path = "/sessions",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionAcceptedResponse> createSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("file") MultipartFile file,
            @RequestParam("requestId") String requestId) {
        SessionAcceptedResponse accepted = sessionService.createSession(loginUser, file, requestId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(path = "/sessions/latest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionDetailResponse> getLatestSession(
            @AuthenticationPrincipal LoginUser loginUser) {
        return sessionService.getLatestSession(loginUser)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(path = "/sessions/{sessionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionDetailResponse> getSessionDetail(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(sessionService.getSessionDetail(loginUser, sessionId));
    }

    @GetMapping(path = "/sessions/{sessionId}/events")
    public ResponseEntity<NagagiErrorResponse> streamEvents(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "afterSeq", defaultValue = "0") long afterSeq,
            HttpServletResponse response) {
        try {
            sessionService.streamEvents(loginUser, sessionId, afterSeq, response);
            return null;
        } catch (NagagiException failure) {
            return buildNagagiError(failure);
        } catch (ResponseStatusException failure) {
            return buildStatusError(failure);
        }
    }

    @RequestMapping(
            path = "/sessions/{sessionId}/media",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<NagagiErrorResponse> streamMedia(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            boolean headOnly = "HEAD".equalsIgnoreCase(request.getMethod());
            sessionService.streamMedia(loginUser, sessionId, rangeHeader, headOnly, response);
            return null;
        } catch (NagagiException failure) {
            return buildNagagiError(failure);
        } catch (ResponseStatusException failure) {
            return buildStatusError(failure);
        }
    }

    @PostMapping(
            path = "/sessions/{sessionId}/detections/{detectionId}/exit",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DetectionItem> exitDetection(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @PathVariable("detectionId") String detectionId,
            @RequestBody AdminExitRequest request) {
        return ResponseEntity.ok(sessionService.exitDetection(loginUser, sessionId, detectionId, request));
    }

    @PostMapping(
            path = "/sessions/{sessionId}/cancel",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionCancelResponse> cancelSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(sessionService.cancelSession(loginUser, sessionId));
    }

    @ExceptionHandler(NagagiException.class)
    public ResponseEntity<NagagiErrorResponse> handleNagagiException(NagagiException failure) {
        return buildNagagiError(failure);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<NagagiErrorResponse> handleResponseStatus(ResponseStatusException failure) {
        return buildStatusError(failure);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<NagagiErrorResponse> handleMissingPart(MissingServletRequestPartException failure) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new NagagiErrorResponse(
                        "MISSING_REQUEST_PART",
                        failure.getRequestPartName() + " 파트가 필요합니다."));
    }

    private ResponseEntity<NagagiErrorResponse> buildNagagiError(NagagiException failure) {
        return ResponseEntity.status(failure.getStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new NagagiErrorResponse(
                        failure.getCode(),
                        failure.getMessage(),
                        failure.getDetails()));
    }

    private ResponseEntity<NagagiErrorResponse> buildStatusError(ResponseStatusException failure) {
        HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new NagagiErrorResponse(
                        status.name(),
                        failure.getReason() != null ? failure.getReason() : status.getReasonPhrase()));
    }
}
