package com.example.chagok.payment.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

import com.example.chagok.Parking_record.model.entity.PaymentState;

// 주차 기록 하나의 요금 계산 결과 (계산은 FeeCalculator, 여기는 결과만 담음)
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeeDto {

    private Long recordId;
    private String plateNumber;
    private LocalDateTime entryTime;
    private LocalDateTime calculatedAt;   // 이 시각까지 요금 (결제하면 paid_until이 됨)
    private long parkedMinutes;           // 총 주차 시간 (분)
    private long freeMinutes;             // 무료 시간 (회차 + 회원 등급 혜택)
    private long chargedMinutes;          // 요금을 매긴 시간 = 주차 - 무료 (0 이상)
    private int amount;                   // 낼 금액 (원), 일 최대 요금 적용 후
    private PaymentState paymentState;    // UNPAID / PAID / FREE
}