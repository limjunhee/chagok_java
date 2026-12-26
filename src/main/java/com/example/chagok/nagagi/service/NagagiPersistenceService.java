package com.example.chagok.nagagi.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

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
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.nagagi.NagagiException;
import com.example.chagok.nagagi.dto.NagagiDtos.DetectionItem;
import com.example.chagok.nagagi.repository.NagagiDomainQueryRepository;
import com.example.chagok.nagagi.service.NagagiFeeCalculatorAdapter.FeeCalculationResult;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.repository.VehicleRepository;

import lombok.RequiredArgsConstructor;

/**
 * 나가기 DB 조회·실시간 요금 계산·관리자 최종 출차 처리 서비스.
 * - 별도 나가기 전용 DB 테이블 없이 기존 도메인 테이블과 공용 push_send_log만 사용한다.
 * - 요금은 기존 FeeCalculator 규칙으로 실시간 계산한다.
 */
@Service
@RequiredArgsConstructor
public class NagagiPersistenceService {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static final String RECOGNITION_CONFIRMED = "CONFIRMED";
    public static final String RECOGNITION_UNREADABLE = "UNREADABLE";

    private final AccessChecker accessChecker;
    private final NagagiDomainQueryRepository domainQueryRepository;
    private final NagagiFeeCalculatorAdapter feeAdapter;
    private final NagagiPushService pushService;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final SeatRepository seatRepository;
    private final PaymentRepository paymentRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final Clock clock;

    public LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(SEOUL).toLocalDateTime();
    }

    @Transactional(readOnly = true)
    public AuthorizedAdminBranch resolveAuthorizedAdmin(LoginUser loginUser) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long branchId = admin.getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);
        return new AuthorizedAdminBranch(admin.getAdminId(), branchId);
    }

    @Transactional(readOnly = true)
    public void verifyAdminSessionOwnership(LoginUser loginUser, Long ownerAdminId, Long branchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        accessChecker.checkAdminBranch(loginUser, branchId);
        if (!admin.getAdminId().equals(ownerAdminId)) {
            throw NagagiException.forbidden("SESSION_FORBIDDEN", "본인이 시작한 나가기 분석 세션만 접근할 수 있습니다.");
        }
    }

    /**
     * Python plate_confirmed 수신 즉시 차량·회원·단일 미출차 기록을 매칭하고
     * 기존 FeeCalculator 규칙으로 현재 요금을 실시간 산정한다.
     * - 번호판 인식만으로 출차(EXITED) 처리하지 않는다.
     */
    @Transactional(readOnly = true)
    public ConfirmedMatchResult matchConfirmedDetection(ConfirmedDetectionCommand cmd) {
        String normalizedPlate = normalizePlate(cmd.plateNumber());

        if (normalizedPlate == null) {
            DetectionRecord det = new DetectionRecord(
                    cmd.detectionId(), null, RECOGNITION_UNREADABLE, cmd.videoTimeMs(),
                    cmd.recognizedAt(), null, null, null, "번호판 문자열이 비어 있어 인식할 수 없습니다.");
            return new ConfirmedMatchResult(det, buildDetectionItemWithEntities(det, null, null, null), false);
        }

        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpace(normalizedPlate).orElse(null);
        if (vehicle == null) {
            DetectionRecord det = new DetectionRecord(
                    cmd.detectionId(), normalizedPlate, RECOGNITION_CONFIRMED, cmd.videoTimeMs(),
                    cmd.recognizedAt(), null, null, null, "등록된 차량 정보를 찾을 수 없습니다.");
            return new ConfirmedMatchResult(det, buildDetectionItemWithEntities(det, null, null, null), false);
        }

        Long vehicleId = vehicle.getVehicleId();
        MemberEntity ownerMember = findApprovedOwnerMember(vehicleId);
        Long memberId = ownerMember == null ? null : ownerMember.getMemberId();

        List<ParkingRecordEntity> openRecords = domainQueryRepository.findOpenRecordsWithDetails(
                cmd.branchId(), vehicleId);

        if (openRecords.isEmpty()) {
            DetectionRecord det = new DetectionRecord(
                    cmd.detectionId(), vehicle.getPlateNumber(), RECOGNITION_CONFIRMED, cmd.videoTimeMs(),
                    cmd.recognizedAt(), vehicleId, memberId, null, "담당 지점에 미출차 주차 기록이 없습니다.");
            return new ConfirmedMatchResult(det, buildDetectionItemWithEntities(det, null, null, null), false);
        }

        if (openRecords.size() > 1) {
            DetectionRecord det = new DetectionRecord(
                    cmd.detectionId(), vehicle.getPlateNumber(), RECOGNITION_CONFIRMED, cmd.videoTimeMs(),
                    cmd.recognizedAt(), vehicleId, memberId, null,
                    "담당 지점에 미출차 주차 기록이 " + openRecords.size() + "건 충돌하여 자동 선택할 수 없습니다.");
            return new ConfirmedMatchResult(det, buildDetectionItemWithEntities(det, null, null, null), false);
        }

        ParkingRecordEntity matchedRecord = openRecords.get(0);
        FeeCalculationResult calc = feeAdapter.calculateAt(matchedRecord, ownerMember, cmd.recognizedAt());

        boolean shouldTriggerPush = matchedRecord.getStatus() == RecordStatus.EXITING
                && matchedRecord.getExitTime() == null
                && calc.amountDue() > 0;

        DetectionRecord det = new DetectionRecord(
                cmd.detectionId(),
                vehicle.getPlateNumber(),
                RECOGNITION_CONFIRMED,
                cmd.videoTimeMs(),
                cmd.recognizedAt(),
                vehicleId,
                memberId,
                matchedRecord.getRecordId(),
                null);

        DetectionItem dto = buildDetectionItemWithEntities(det, matchedRecord, ownerMember, calc);
        return new ConfirmedMatchResult(det, dto, shouldTriggerPush);
    }

    /**
     * 관리자 최종 출차 처리:
     * - status=EXITING AND exitTime IS NULL일 때만 허용 (미정산 허용).
     * - 이미 EXITED이면 exitTime을 보존하고 멱등 반환(중복 클릭 및 앱 결제 자동 출차 경합 안전).
     */
    @Transactional
    public DetectionItem executeAdminExit(LoginUser loginUser, DetectionRecord detection) {
        if (detection.recordId() == null) {
            throw NagagiException.conflict(
                    "RECORD_NOT_MATCHED",
                    detection.matchErrorReason() != null
                            ? detection.matchErrorReason()
                            : "연결된 미출차 주차 기록이 없어 출차 처리할 수 없습니다.");
        }

        Long recordId = detection.recordId();
        ParkingRecordEntity record = domainQueryRepository.findRecordByIdForUpdate(recordId)
                .orElseThrow(() -> NagagiException.notFound("RECORD_NOT_FOUND", "주차 기록을 찾을 수 없습니다."));
        accessChecker.checkAdminBranch(loginUser, record.getBranch().getBranchId());

        MemberEntity owner = findApprovedOwnerMember(record.getVehicle().getVehicleId());

        // 이미 출차 완료된 경우 멱등 반환 (exitTime 미변경)
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            return buildDetectionItemWithEntities(detection, record, owner, null);
        }

        if (record.getStatus() != RecordStatus.EXITING) {
            throw NagagiException.conflict(
                    "INVALID_RECORD_STATUS",
                    "출차 진행 중(EXITING) 상태의 차량만 관리자 출차할 수 있습니다. (현재 상태: " + record.getStatus().name() + ")",
                    Map.of("recordId", recordId, "recordStatus", record.getStatus().name()));
        }

        LocalDateTime now = nowSeoul();
        FeeCalculationResult calc = feeAdapter.calculateAt(record, owner, now);
        int finalFee = calc.totalFee();
        int paidAmount = calc.alreadyPaid();
        PaymentState paymentState = NagagiFeeCalculatorAdapter.resolveFinalPaymentState(finalFee, paidAmount);

        releaseVehicleSeatIfStillLinkedToHistoricalSeat(record, now);

        record.setStatus(RecordStatus.EXITED);
        record.setExitTime(now);
        record.setFeeAmount(finalFee);
        record.setPaymentState(paymentState);
        parkingRecordRepository.saveAndFlush(record);

        Long branchId = record.getBranch().getBranchId();
        publishAfterCommit(new NagagiRecordStateChangedEvent(recordId, branchId, "ADMIN_EXIT"));

        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
        }

        return buildDetectionItemWithEntities(detection, record, owner, calc);
    }

    @Transactional(readOnly = true)
    public DetectionItem buildDetectionItem(DetectionRecord row) {
        ParkingRecordEntity record = row.recordId() == null
                ? null
                : parkingRecordRepository.findById(row.recordId()).orElse(null);
        MemberEntity owner = (record != null && record.getVehicle() != null)
                ? findApprovedOwnerMember(record.getVehicle().getVehicleId())
                : null;
        return buildDetectionItemWithEntities(row, record, owner, null);
    }

    private DetectionItem buildDetectionItemWithEntities(
            DetectionRecord row,
            ParkingRecordEntity record,
            MemberEntity owner,
            FeeCalculationResult precomputedCalc) {
        if (RECOGNITION_UNREADABLE.equals(row.recognitionStatus())) {
            String reason = row.matchErrorReason() != null
                    ? row.matchErrorReason()
                    : "번호판을 인식하지 못했습니다.";
            return new DetectionItem(
                    row.detectionId(), null, row.recognitionStatus(), row.videoTimeMs(), row.recognizedAt(),
                    null, null, null, null, null, null, null, null, null, null, null, null,
                    NagagiPushService.STATUS_NOT_REQUIRED, false, reason);
        }

        if (record == null) {
            String reason = row.matchErrorReason() != null
                    ? row.matchErrorReason()
                    : "담당 지점에 미출차 주차 기록이 없습니다.";
            return new DetectionItem(
                    row.detectionId(), row.plateNumber(), row.recognitionStatus(), row.videoTimeMs(), row.recognizedAt(),
                    row.vehicleId(), row.memberId(), row.recordId(), null, null, null, null, null,
                    null, null, null, null, NagagiPushService.STATUS_NOT_REQUIRED, false, reason);
        }

        Long recordId = record.getRecordId();
        int paidAmount = paymentRepository.sumDoneAmount(recordId);

        Integer totalFee;
        Integer amountDue;
        Long parkedMinutes;
        Long freeMinutes;
        PaymentState paymentState;

        if (record.getExitTime() != null) {
            FeeCalculationResult calc = precomputedCalc != null
                    ? precomputedCalc
                    : feeAdapter.calculateAt(record, owner, record.getExitTime());
            int finalFee = record.getFeeAmount() != null ? record.getFeeAmount() : calc.totalFee();
            parkedMinutes = calc.feeDto().getParkedMinutes();
            freeMinutes = calc.feeDto().getFreeMinutes();
            totalFee = finalFee;
            amountDue = Math.max(0, finalFee - paidAmount);
            paymentState = NagagiFeeCalculatorAdapter.resolveFinalPaymentState(finalFee, paidAmount);
        } else {
            FeeCalculationResult calc = precomputedCalc != null
                    ? precomputedCalc
                    : feeAdapter.calculateAt(record, owner, nowSeoul());
            parkedMinutes = calc.feeDto().getParkedMinutes();
            freeMinutes = calc.feeDto().getFreeMinutes();
            totalFee = calc.totalFee();
            amountDue = calc.amountDue();
            paymentState = NagagiFeeCalculatorAdapter.resolvePaymentState(amountDue, paidAmount);
        }

        String pushStatus = pushService.resolvePushStatus(recordId);

        boolean canExit;
        String blockReason;
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            canExit = false;
            blockReason = "이미 출차 완료된 차량입니다.";
        } else if (record.getStatus() != RecordStatus.EXITING) {
            canExit = false;
            blockReason = "출차 진행 중(EXITING) 상태의 차량만 출차할 수 있습니다. (현재: " + record.getStatus().name() + ")";
        } else {
            canExit = true;
            blockReason = null;
        }

        return new DetectionItem(
                row.detectionId(),
                row.plateNumber(),
                row.recognitionStatus(),
                row.videoTimeMs(),
                row.recognizedAt(),
                row.vehicleId(),
                row.memberId(),
                recordId,
                record.getStatus().name(),
                record.getEntryTime(),
                record.getExitTime(),
                parkedMinutes,
                freeMinutes,
                totalFee,
                paidAmount,
                amountDue,
                paymentState.name(),
                pushStatus,
                canExit,
                blockReason);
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

    private void releaseVehicleSeatIfStillLinkedToHistoricalSeat(ParkingRecordEntity record, LocalDateTime now) {
        SeatEntity recordSeat = record.getSeat();
        if (recordSeat == null) {
            return;
        }
        Long vehicleId = record.getVehicle().getVehicleId();
        VehicleEntity vehicle = vehicleRepository.findByIdForUpdate(vehicleId).orElse(record.getVehicle());
        if (vehicle.getSeat() == null || !vehicle.getSeat().getSeatId().equals(recordSeat.getSeatId())) {
            return;
        }
        SeatEntity lockedSeat = seatRepository.findByIdForUpdate(recordSeat.getSeatId()).orElse(null);
        if (lockedSeat == null) {
            return;
        }
        boolean stillInUseByOther = parkingRecordRepository.findOpenRecordsBySeat(lockedSeat.getSeatId()).stream()
                .anyMatch(other -> !other.getRecordId().equals(record.getRecordId()))
                || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(lockedSeat.getSeatId(), vehicleId);
        ParkingStateTransitions.release(vehicle, lockedSeat, now, stillInUseByOther);
        vehicleRepository.saveAndFlush(vehicle);
        seatRepository.saveAndFlush(lockedSeat);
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

    private static String normalizePlate(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.replaceAll("\\s+", "").trim();
        return normalized.isEmpty() ? null : normalized;
    }

    public record AuthorizedAdminBranch(Long adminId, Long branchId) {
    }

    public record ConfirmedDetectionCommand(
            String sessionId,
            Long branchId,
            String detectionId,
            String plateNumber,
            Long videoTimeMs,
            LocalDateTime recognizedAt) {
    }

    public record DetectionRecord(
            String detectionId,
            String plateNumber,
            String recognitionStatus,
            Long videoTimeMs,
            LocalDateTime recognizedAt,
            Long vehicleId,
            Long memberId,
            Long recordId,
            String matchErrorReason) {
    }

    public record ConfirmedMatchResult(
            DetectionRecord detection,
            DetectionItem item,
            boolean shouldTriggerPush) {
    }
}
