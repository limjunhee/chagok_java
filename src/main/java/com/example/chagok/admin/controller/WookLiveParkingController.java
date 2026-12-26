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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionAcceptedResponse;
import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionCancelResponse;
import com.example.chagok.admin.model.dto.WookLiveParkingDtos.SessionStatusResponse;
import com.example.chagok.admin.service.WookLiveParkingException;
import com.example.chagok.admin.service.WookLiveParkingService;
import com.example.chagok.config.error.ApiErrorResponse;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping(WookLiveParkingService.BASE_PATH)
public class WookLiveParkingController {

    private final WookLiveParkingService wookLiveParkingService;

    @PostMapping(
            path = "/sessions",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionAcceptedResponse> createSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("plateVideo") MultipartFile plateVideo,
            @RequestParam("parkingVideo") MultipartFile parkingVideo,
            @RequestParam("zoneId") Long zoneId) {
        SessionAcceptedResponse accepted = wookLiveParkingService.createSession(
                loginUser, plateVideo, parkingVideo, zoneId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping(path = "/sessions/{sessionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionStatusResponse> getSessionStatus(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookLiveParkingService.getSessionStatus(loginUser, sessionId));
    }

    @RequestMapping(
            path = "/sessions/{sessionId}/video",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<ApiErrorResponse> streamResultVideo(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            boolean headOnly = "HEAD".equalsIgnoreCase(request.getMethod());
            wookLiveParkingService.streamResultVideo(
                    loginUser, sessionId, rangeHeader, headOnly, request, response);
            return null;
        } catch (WookLiveParkingException failure) {
            return buildError(failure, request);
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApiErrorResponse(
                            status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @PostMapping(
            path = "/sessions/{sessionId}/cancel",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionCancelResponse> cancelSession(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok(wookLiveParkingService.cancelSession(loginUser, sessionId));
    }

    @ExceptionHandler(WookLiveParkingException.class)
    public ResponseEntity<ApiErrorResponse> handleLiveParkingException(
            WookLiveParkingException failure, HttpServletRequest request) {
        return buildError(failure, request);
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

    private ResponseEntity<ApiErrorResponse> buildError(
            WookLiveParkingException failure, HttpServletRequest request) {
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
