package com.example.chagok.payment.controller;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.model.dto.PaymentDto;
import com.example.chagok.payment.model.dto.PaymentReadyDto;
import com.example.chagok.payment.service.PaymentService;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

// 주차 요금 조회와 앱 사전 정산(결제 준비 → 토스 결제창 → 승인) 요청을 처리합니다.
@RestController
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    // 회원: 내 차량들의 아직 출차하지 않은 주차 기록 + 지금까지 요금
    @GetMapping("/get_myParking")
    public List<FeeDto> getMyParking(@AuthenticationPrincipal LoginUser loginUser) {
        return paymentService.getMyParking(loginUser);
    }

    // 회원: 주차 기록 하나의 지금 요금 (결제 전 금액 확인용)
    @GetMapping("/get_paymentFee")
    public FeeDto getPaymentFee(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam("recordId") Long recordId) {
        return paymentService.getFee(loginUser, recordId);
    }

    // 회원: 결제 준비 - 서버가 금액을 계산하고 주문번호(orderId)를 발급해 READY로 저장
    // 앱은 응답의 orderId, orderName, amount로 토스 결제창을 엽니다.
    @PostMapping("/post_paymentReady")
    public ResponseEntity<PaymentReadyDto> postPaymentReady(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody ReadyRequest request) {
        PaymentReadyDto ready = paymentService.ready(loginUser, request.recordId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ready);
    }

    // 회원: 결제 승인 - 결제창 성공 후 받은 값으로 토스에 승인 요청 → DONE
    // 같은 orderId로 다시 와도 한 번만 처리하고, 이미 끝났으면 저장된 결과를 돌려줍니다 (멱등).
    @PostMapping("/post_paymentConfirm")
    public PaymentDto postPaymentConfirm(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody ConfirmRequest request) {
        return paymentService.confirm(loginUser, request.paymentKey(), request.orderId(), request.amount());
    }

    // 회원: 결제창에서 실패·취소했을 때 기록 (READY → FAILED)
    @PostMapping("/post_paymentFail")
    public PaymentDto postPaymentFail(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody FailRequest request) {
        return paymentService.fail(loginUser, request.orderId(), request.code(), request.message());
    }

    // 회원: 내 결제 내역 (최근 순)
    @GetMapping("/get_myPayments")
    public List<PaymentDto> getMyPayments(@AuthenticationPrincipal LoginUser loginUser) {
        return paymentService.getMyPayments(loginUser);
    }

    // 관리자: 담당 지점의 결제 내역 (?date=2026-12-15, 없으면 오늘)
    @GetMapping("/get_paymentAll")
    public List<PaymentDto> getPaymentAll(@AuthenticationPrincipal LoginUser loginUser,
            @RequestParam(value = "date", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return paymentService.getBranchPayments(loginUser, date);
    }

    // 관리자: 결제 취소(전액 환불) - 담당 지점의 완료된 결제만
    // 같은 orderId로 다시 와도 한 번만 처리하고, 이미 취소됐으면 저장된 결과를 돌려줍니다 (멱등).
    @PostMapping("/post_paymentCancel")
    public PaymentDto postPaymentCancel(@AuthenticationPrincipal LoginUser loginUser,
            @RequestBody CancelRequest request) {
        return paymentService.cancel(loginUser, request.orderId(), request.reason());
    }

    // 결제 준비 요청 본문
    public record ReadyRequest(Long recordId) {
    }

    // 결제 승인 요청 본문 (토스 결제창 성공 콜백에서 받은 값 그대로)
    public record ConfirmRequest(String paymentKey, String orderId, Integer amount) {
    }

    // 결제 실패 요청 본문 (토스 실패 콜백의 code, message)
    public record FailRequest(String orderId, String code, String message) {
    }

    // 결제 취소 요청 본문 (reason이 없으면 관리자 취소)
    public record CancelRequest(String orderId, String reason) {
    }
}