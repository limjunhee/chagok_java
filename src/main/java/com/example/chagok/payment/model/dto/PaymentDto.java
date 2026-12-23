package com.example.chagok.payment.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;

// 결제 한 건 (승인 결과, 내 결제 내역, 관리자 결제 내역)
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentDto {

    private Long paymentId;
    private String orderId;
    private Long recordId;
    private String plateNumber;
    private int amount;
    private PaymentStatus status;        // READY / PROCESSING / DONE / FAILED / CANCELED
    private LocalDateTime paidUntil;     // 이 시각까지 요금을 냄 (출차 유예 계산 기준)
    private LocalDateTime approvedAt;    // 토스 승인 시각
    private String failReason;           // 실패했을 때만
    private LocalDateTime createdAt;

    public static PaymentDto from(PaymentEntity payment) {
        return PaymentDto.builder()
                .paymentId(payment.getPaymentId())
                .orderId(payment.getOrderId())
                .recordId(payment.getRecord().getRecordId())
                .plateNumber(payment.getRecord().getVehicle().getPlateNumber())
                .amount(payment.getAmount())
                .status(payment.getStatus())
                .paidUntil(payment.getPaidUntil())
                .approvedAt(payment.getApprovedAt())
                .failReason(payment.getFailReason())
                .createdAt(payment.getCreatedAt())
                .build();
    }
}