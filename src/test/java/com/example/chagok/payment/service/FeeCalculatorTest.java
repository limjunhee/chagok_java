package com.example.chagok.payment.service;

import com.example.chagok.payment.model.entity.FeePolicyEntity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

// 주차 요금 규칙 테스트 (DB·스프링 없이 계산만 확인)
// 기본 요금: 10분당 1,000원 / 하루 최대 30,000원
class FeeCalculatorTest {

    private final FeeCalculator calculator = new FeeCalculator();

    private final FeePolicyEntity policy = FeePolicyEntity.builder()
            .graceFreeMinutes(30)
            .unitMinutes(10)
            .unitPrice(1000)
            .dailyMax(30000)
            .exitGraceMinutes(15)
            .memberFreeMinutes(60)
            .vipFreeMinutes(120)
            .build();

    @Test
    void 요금낼_시간이_없으면_0원() {
        assertEquals(0, calculator.feeFor(0, 20, policy));
    }

    @Test
    void 단위시간은_올림() {
        assertEquals(1000, calculator.feeFor(10, 70, policy)); // 10분 → 1단위
        assertEquals(2000, calculator.feeFor(11, 71, policy)); // 11분 → 2단위
    }

    @Test
    void 하루_최대요금을_넘지_않음() {
        assertEquals(30000, calculator.feeFor(600, 600, policy)); // 10시간 = 60,000원 → 30,000원
    }

    @Test
    void 하루가_넘으면_날짜별_최대요금() {
        assertEquals(60000, calculator.feeFor(1500, 1500, policy)); // 25시간 → 2일치 상한 60,000원
    }

    @Test
    void 최대요금보다_적으면_그대로() {
        assertEquals(12000, calculator.feeFor(120, 120, policy)); // 2시간 → 12,000원
    }
}
