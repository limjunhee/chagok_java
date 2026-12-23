package com.example.chagok.payment.service;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.model.entity.FeePolicyEntity;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

// 주차 요금 계산 규칙
// 1) 회차: 주차 시간이 회차 무료 시간 이하면 전부 무료
// 2) 회원 무료: 일반 회원·VIP 등급별 무료 시간을 뺌 (비회원은 없음)
// 3) 요금: 남은 시간을 단위 시간으로 올림 × 단가
// 4) 상한: 24시간마다 일 최대 요금까지만
// 5) 이미 낸 금액을 빼고 낼 금액 계산 (추가 요금)
@Component
public class FeeCalculator {

    private static final long MINUTES_PER_DAY = 24 * 60;

    public FeeDto calculate(ParkingRecordEntity record, MemberEntity member, FeePolicyEntity policy,
            LocalDateTime now, int alreadyPaid) {

        long parked = Math.max(0, Duration.between(record.getEntryTime(), now).toMinutes());

        long free;
        if (parked <= policy.getGraceFreeMinutes()) {
            free = parked;                                   // 회차: 전부 무료
        } else {
            free = memberFreeMinutes(member, policy);        // 회원 등급 무료 시간
        }
        long charged = Math.max(0, parked - free);

        int total = feeFor(charged, parked, policy);
        int due = Math.max(0, total - alreadyPaid);          // 이미 낸 만큼 빼기

        return FeeDto.builder()
                .recordId(record.getRecordId())
                .plateNumber(record.getVehicle().getPlateNumber())
                .entryTime(record.getEntryTime())
                .calculatedAt(now)
                .parkedMinutes(parked)
                .freeMinutes(Math.min(free, parked))
                .chargedMinutes(charged)
                .amount(due)
                .paymentState(stateOf(due, alreadyPaid))
                .build();
    }

    // 요금 = 단위 시간 올림 × 단가, 단 24시간마다 일 최대 요금까지
    int feeFor(long chargedMinutes, long parkedMinutes, FeePolicyEntity policy) {
        if (chargedMinutes <= 0) {
            return 0;
        }
        long units = (chargedMinutes + policy.getUnitMinutes() - 1) / policy.getUnitMinutes(); // 올림
        long fee = units * policy.getUnitPrice();

        long days = Math.max(1, (parkedMinutes + MINUTES_PER_DAY - 1) / MINUTES_PER_DAY);      // 시작한 날 수
        long cap = days * policy.getDailyMax();
        return (int) Math.min(fee, cap);
    }

    private long memberFreeMinutes(MemberEntity member, FeePolicyEntity policy) {
        if (member == null) {
            return 0;                                         // 비회원
        }
        return member.getGrade() == MemberGrade.VIP
                ? policy.getVipFreeMinutes()
                : policy.getMemberFreeMinutes();
    }

    private PaymentState stateOf(int due, int alreadyPaid) {
        if (due > 0) {
            return PaymentState.UNPAID;
        }
        return alreadyPaid > 0 ? PaymentState.PAID : PaymentState.FREE;
    }
}