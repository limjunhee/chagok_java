package com.example.chagok.nagagi.service;

import java.time.LocalDateTime;

import org.springframework.stereotype.Component;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.nagagi.entity.NagagiFeeSnapshotEntity;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.model.entity.FeePolicyEntity;
import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;
import com.example.chagok.payment.repository.FeePolicyRepository;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.payment.service.FeeCalculator;

import lombok.RequiredArgsConstructor;

/**
 * 기존 FeeCalculator와 저장소를 재사용하는 나가기 전용 요금 계산 어댑터.
 * 기존 PaymentService의 private 메서드를 reflection으로 호출하지 않고
 * 동일한 지점 요금 정책·기본 정책·출차 유예·기결제 차감 규칙을 그대로 적용한다.
 */
@Component
@RequiredArgsConstructor
public class NagagiFeeCalculatorAdapter {

    private final FeeCalculator feeCalculator;
    private final FeePolicyRepository feePolicyRepository;
    private final PaymentRepository paymentRepository;

    public FeeCalculationResult calculateAt(
            ParkingRecordEntity record,
            MemberEntity member,
            LocalDateTime referenceTime) {
        FeePolicyEntity policy = resolvePolicy(record.getBranch());
        int alreadyPaid = paymentRepository.sumDoneAmount(record.getRecordId());

        // 결제 후 출차 유예 시간 안이면 마지막 결제 기준 시각(paidUntil)을 유지한다.
        LocalDateTime effectiveCalcAt = paymentRepository
                .findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(record.getRecordId(), PaymentStatus.DONE)
                .map(PaymentEntity::getPaidUntil)
                .filter(paidUntil -> !referenceTime.isAfter(paidUntil.plusMinutes(policy.getExitGraceMinutes())))
                .orElse(referenceTime);

        FeeDto grossFee = feeCalculator.calculate(record, member, policy, effectiveCalcAt, 0);
        FeeDto netFee = feeCalculator.calculate(record, member, policy, effectiveCalcAt, alreadyPaid);

        int totalFee = Math.max(0, grossFee.getAmount());
        int amountDue = Math.max(0, netFee.getAmount());

        return new FeeCalculationResult(
                netFee,
                effectiveCalcAt,
                totalFee,
                alreadyPaid,
                amountDue);
    }

    public FeeDto buildFeeDtoFromSnapshot(NagagiFeeSnapshotEntity snapshot, int paidAmount) {
        int safePaid = Math.max(0, paidAmount);
        int due = Math.max(0, snapshot.getTotalFee() - safePaid);
        PaymentState state = resolvePaymentState(due, safePaid);

        return FeeDto.builder()
                .recordId(snapshot.getRecordId())
                .plateNumber(snapshot.getPlateNumber())
                .entryTime(snapshot.getEntryTime())
                .calculatedAt(snapshot.getCalculatedAt())
                .parkedMinutes(snapshot.getParkedMinutes())
                .freeMinutes(snapshot.getFreeMinutes())
                .chargedMinutes(snapshot.getChargedMinutes())
                .amount(due)
                .paymentState(state)
                .build();
    }

    public static PaymentState resolvePaymentState(int amountDue, int paidAmount) {
        if (amountDue > 0) {
            return PaymentState.UNPAID;
        }
        return paidAmount > 0 ? PaymentState.PAID : PaymentState.FREE;
    }

    public static PaymentState resolveFinalPaymentState(int finalFee, int paidAmount) {
        if (finalFee <= 0) {
            return paidAmount > 0 ? PaymentState.PAID : PaymentState.FREE;
        }
        return paidAmount >= finalFee ? PaymentState.PAID : PaymentState.UNPAID;
    }

    public FeePolicyEntity resolvePolicy(BranchEntity branch) {
        return feePolicyRepository.findByBranch_BranchId(branch.getBranchId())
                .orElseGet(() -> defaultPolicy(branch));
    }

    // 기존 PaymentService와 동일한 기본 요금 정책
    public FeePolicyEntity defaultPolicy(BranchEntity branch) {
        return FeePolicyEntity.builder()
                .branch(branch)
                .graceFreeMinutes(30)
                .unitMinutes(10)
                .unitPrice(1000)
                .dailyMax(30000)
                .exitGraceMinutes(15)
                .memberFreeMinutes(60)
                .vipFreeMinutes(120)
                .build();
    }

    public record FeeCalculationResult(
            FeeDto feeDto,
            LocalDateTime effectiveCalcAt,
            int totalFee,
            int alreadyPaid,
            int amountDue) {
    }
}
