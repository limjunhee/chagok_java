package com.example.chagok.nagagi.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.Parking_record.service.ParkingStateTransitions;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.nagagi.repository.NagagiDomainQueryRepository;
import com.example.chagok.nagagi.service.NagagiFeeCalculatorAdapter.FeeCalculationResult;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.repository.VehicleRepository;

import lombok.RequiredArgsConstructor;

/**
 * 기존 앱 결제 흐름(PaymentService)과 결제 성공 자동 출차를 연결하는 신규 서비스.
 * - 요금은 기존 FeeCalculator 규칙으로 실시간 계산한다.
 * - 연결 지점(docs/nagagi-spring-integration.md 참고):
 *   1) PaymentService.confirm -> DONE 확정 트랜잭션 안에서 onPaymentConfirmed(done)
 *   2) PaymentService.recoverProcessing -> DONE 확정 트랜잭션 안에서 onPaymentConfirmed(payment)
 */
@Service
@RequiredArgsConstructor
public class NagagiPaymentIntegrationService {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final NagagiDomainQueryRepository domainQueryRepository;
    private final NagagiFeeCalculatorAdapter feeAdapter;
    private final PaymentRepository paymentRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final VehicleRepository vehicleRepository;
    private final SeatRepository seatRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final Clock clock;

    /**
     * 앱 요금 조회 및 결제 준비 시 사용할 실시간 요금을 산정한다.
     */
    @Transactional(readOnly = true)
    public FeeDto quoteForApp(ParkingRecordEntity record, MemberEntity member, LocalDateTime now) {
        return feeAdapter.calculateAt(record, member, now).feeDto();
    }

    /**
     * 시연 예외 규칙: 서버에서 승인되어 PaymentStatus.DONE이 확정된 결제만 자동 출차 처리한다.
     * - confirm 성공 경로와 recoverProcessing 복구 성공 경로 모두에서 호출한다.
     * - READY / PROCESSING / FAILED / CANCELED 상태에서는 아무 작업도 하지 않는다.
     * - 스캔 세션이 없어도 자동 출차하며, ENTERED/PARKED/EXITING/NEEDS_CHECK 모두 EXITED로 전환한다.
     * - 이미 출차한 기록이면 멱등 반환하고 exitTime을 덮어쓰지 않는다.
     * - PARKED 등에서 바로 출차할 때 차량 현재 주차면 연결 및 점유를 정리하되,
     *   record.seat 과거 이력은 보존하고 다른 차량이 사용 중인 주차면은 EMPTY로 바꾸지 않는다.
     */
    @Transactional
    public AutoExitOutcome onPaymentConfirmed(PaymentEntity payment) {
        if (payment == null || payment.getStatus() != PaymentStatus.DONE) {
            return AutoExitOutcome.ignored("PAYMENT_NOT_DONE");
        }
        ParkingRecordEntity paymentRecord = payment.getRecord();
        if (paymentRecord == null || paymentRecord.getRecordId() == null) {
            return AutoExitOutcome.ignored("RECORD_MISSING");
        }

        Long recordId = paymentRecord.getRecordId();
        ParkingRecordEntity record = domainQueryRepository.findRecordByIdForUpdate(recordId)
                .orElse(null);
        if (record == null) {
            return AutoExitOutcome.ignored("RECORD_NOT_FOUND");
        }
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            return AutoExitOutcome.alreadyExited(record.getRecordId(), record.getExitTime());
        }

        // 결제 승인 시각을 출차 기준 시각으로 일관되게 사용
        LocalDateTime exitAt = payment.getApprovedAt() != null ? payment.getApprovedAt() : nowSeoul();

        // 1) 주차면 물리 점유 및 차량 현재 위치 정리 (record.seat 과거 이력은 보존)
        releaseSeatIfStillOccupiedByThisRecord(record, exitAt);

        // 2) 최종 요금과 정산 상태 확정 (실시간 FeeCalculator 기준)
        paymentRepository.flush();
        int totalPaid = paymentRepository.sumDoneAmount(recordId);

        MemberEntity owner = findApprovedOwnerMember(record.getVehicle().getVehicleId());
        FeeCalculationResult calc = feeAdapter.calculateAt(record, owner, exitAt);
        int finalFee = totalPaid + calc.amountDue();
        PaymentState finalPaymentState = NagagiFeeCalculatorAdapter.resolveFinalPaymentState(finalFee, totalPaid);

        record.setStatus(RecordStatus.EXITED);
        record.setExitTime(exitAt);
        record.setFeeAmount(finalFee);
        record.setPaymentState(finalPaymentState);
        parkingRecordRepository.saveAndFlush(record);

        Long branchId = record.getBranch().getBranchId();
        publishAfterCommit(new NagagiRecordStateChangedEvent(recordId, branchId, "PAYMENT_DONE_AUTO_EXIT"));

        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
        }

        return AutoExitOutcome.exited(recordId, exitAt, finalFee, finalPaymentState);
    }

    private void releaseSeatIfStillOccupiedByThisRecord(ParkingRecordEntity record, LocalDateTime exitAt) {
        Long vehicleId = record.getVehicle().getVehicleId();
        VehicleEntity vehicle = vehicleRepository.findByIdForUpdate(vehicleId)
                .orElse(record.getVehicle());

        SeatEntity recordSeatRef = record.getSeat();
        Long recordSeatId = recordSeatRef == null ? null : recordSeatRef.getSeatId();
        Long vehicleSeatId = vehicle.getSeat() == null ? null : vehicle.getSeat().getSeatId();

        if (record.getStatus() == RecordStatus.EXITING) {
            if (recordSeatId != null && recordSeatId.equals(vehicleSeatId)) {
                SeatEntity seat = seatRepository.findByIdForUpdate(recordSeatId).orElse(null);
                if (seat != null) {
                    boolean stillInUseByOther = isSeatUsedByOther(seat.getSeatId(), record.getRecordId(), vehicleId);
                    ParkingStateTransitions.release(vehicle, seat, exitAt, stillInUseByOther);
                    vehicleRepository.saveAndFlush(vehicle);
                    seatRepository.saveAndFlush(seat);
                }
            }
            return;
        }

        Long seatIdToRelease = recordSeatId != null ? recordSeatId : vehicleSeatId;
        if (seatIdToRelease == null) {
            return;
        }
        SeatEntity seat = seatRepository.findByIdForUpdate(seatIdToRelease).orElse(null);
        if (seat == null) {
            return;
        }
        boolean stillInUseByOther = isSeatUsedByOther(seat.getSeatId(), record.getRecordId(), vehicleId);
        ParkingStateTransitions.release(vehicle, seat, exitAt, stillInUseByOther);
        vehicleRepository.saveAndFlush(vehicle);
        seatRepository.saveAndFlush(seat);
    }

    private boolean isSeatUsedByOther(Long seatId, Long currentRecordId, Long currentVehicleId) {
        boolean otherOpenRecord = parkingRecordRepository.findOpenRecordsBySeat(seatId).stream()
                .anyMatch(other -> !other.getRecordId().equals(currentRecordId));
        if (otherOpenRecord) {
            return true;
        }
        return vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(seatId, currentVehicleId);
    }

    private MemberEntity findApprovedOwnerMember(Long vehicleId) {
        List<RegisterEntity> registers = domainQueryRepository.findApprovedRegistersByVehicleId(vehicleId);
        if (registers == null || registers.isEmpty()) {
            return null;
        }
        for (RegisterEntity reg : registers) {
            MemberEntity member = reg.getMember();
            if (member != null && member.getStatus() != MemberStatus.WITHDRAWN) {
                return member;
            }
        }
        return null;
    }

    private void publishAfterCommit(NagagiRecordStateChangedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(event);
                }
            });
        } else {
            eventPublisher.publishEvent(event);
        }
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(SEOUL).toLocalDateTime();
    }

    public record AutoExitOutcome(
            boolean exited,
            boolean alreadyExited,
            Long recordId,
            LocalDateTime exitTime,
            Integer feeAmount,
            PaymentState paymentState,
            String reason) {

        static AutoExitOutcome ignored(String reason) {
            return new AutoExitOutcome(false, false, null, null, null, null, reason);
        }

        static AutoExitOutcome alreadyExited(Long recordId, LocalDateTime exitTime) {
            return new AutoExitOutcome(false, true, recordId, exitTime, null, null, "ALREADY_EXITED");
        }

        static AutoExitOutcome exited(
                Long recordId, LocalDateTime exitTime, int feeAmount, PaymentState paymentState) {
            return new AutoExitOutcome(true, false, recordId, exitTime, feeAmount, paymentState, "EXITED");
        }
    }
}
