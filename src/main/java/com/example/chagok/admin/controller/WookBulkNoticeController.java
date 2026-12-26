package com.example.chagok.admin.controller;

import org.springframework.dao.DataIntegrityViolationException;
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
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.CreateRecipientSetRequest;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.CreateSendRequest;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.ErrorBody;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.NoticeMemberPageResponse;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.RecipientSetResponse;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.SendAcceptedResponse;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.SendStatusResponse;
import com.example.chagok.admin.service.WookAdminApiException;
import com.example.chagok.admin.service.WookBulkNoticeService;
import com.example.chagok.config.jwt.LoginUser;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/wook-notices")
public class WookBulkNoticeController {

    private final WookBulkNoticeService bulkNoticeService;

    @GetMapping(path = "/members", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<NoticeMemberPageResponse> getMembers(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(name = "keyword", required = false, defaultValue = "") String keyword,
            @RequestParam(name = "deviceRegistration", required = false, defaultValue = "ALL") String deviceRegistration,
            @RequestParam(name = "platform", required = false, defaultValue = "ALL") String platform,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "10") int size) {
        return ResponseEntity.ok(
                bulkNoticeService.getMembers(loginUser, keyword, deviceRegistration, platform, page, size));
    }

    @PostMapping(
            path = "/recipient-sets",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RecipientSetResponse> createRecipientSet(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestBody CreateRecipientSetRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(bulkNoticeService.createRecipientSet(loginUser, request));
    }

    @PostMapping(
            path = "/sends",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SendAcceptedResponse> createSend(
            @AuthenticationPrincipal LoginUser loginUser,
            @RequestBody CreateSendRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(bulkNoticeService.createSend(loginUser, request));
    }

    @GetMapping(path = "/sends/{sendId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SendStatusResponse> getSendStatus(
            @AuthenticationPrincipal LoginUser loginUser,
            @PathVariable("sendId") String sendId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok(bulkNoticeService.getSendStatus(loginUser, sendId, page, size));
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

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorBody> handleDataIntegrity(DataIntegrityViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody("CONFLICT", "동시 요청 또는 데이터 제약 충돌이 발생했습니다.", null));
    }
}
