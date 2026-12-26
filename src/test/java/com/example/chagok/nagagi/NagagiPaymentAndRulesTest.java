package com.example.chagok.nagagi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.nagagi.repository.NagagiDomainQueryRepository;
import com.example.chagok.nagagi.service.NagagiFeeCalculatorAdapter;
import com.example.chagok.nagagi.service.NagagiPaymentIntegrationService;
import com.example.chagok.nagagi.service.NagagiPaymentIntegrationService.AutoExitOutcome;
import com.example.chagok.nagagi.service.NagagiRecordStateChangedEvent;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.model.entity.FeePolicyEntity;
import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;
import com.example.chagok.payment.repository.FeePolicyRepository;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.payment.service.FeeCalculator;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

class NagagiPaymentAndRulesTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private NagagiDomainQueryRepository domainQueryRepository;
    private FeePolicyRepository feePolicyRepository;
    private PaymentRepository paymentRepository;
    private ParkingRecordRepository parkingRecordRepository;
    private VehicleRepository vehicleRepository;
    private SeatRepository seatRepository;
    private ApplicationEventPublisher eventPublisher;
    private NotificationService notificationService;
    private NagagiFeeCalculatorAdapter feeAdapter;
    private NagagiPaymentIntegrationService integrationService;

    private AtomicReference<Instant> currentInstant;
    private BranchEntity branch;
    private FloorEntity floor;
    private ZoneEntity zone;
    private FeePolicyEntity policy;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        domainQueryRepository = mock(NagagiDomainQueryRepository.class);
        feePolicyRepository = mock(FeePolicyRepository.class);
        paymentRepository = mock(PaymentRepository.class);
        parkingRecordRepository = mock(ParkingRecordRepository.class);
        vehicleRepository = mock(VehicleRepository.class);
        seatRepository = mock(SeatRepository.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        notificationService = mock(NotificationService.class);

        ObjectProvider<NotificationService> notifProvider = mock(ObjectProvider.class);
        when(notifProvider.getIfAvailable()).thenReturn(notificationService);

        currentInstant = new AtomicReference<>(
                LocalDateTime.of(2026, 12, 26, 12, 0, 0).atZone(SEOUL).toInstant());
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return SEOUL;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentInstant.get();
            }
        };

        feeAdapter = new NagagiFeeCalculatorAdapter(new FeeCalculator(), feePolicyRepository, paymentRepository);
        integrationService = new NagagiPaymentIntegrationService(
                domainQueryRepository,
                feeAdapter,
                paymentRepository,
                parkingRecordRepository,
                vehicleRepository,
                seatRepository,
                eventPublisher,
                notifProvider,
                mutableClock);

        branch = BranchEntity.builder()
                .branchId(1L)
                .branchCode("GN")
                .name("강남점")
                .address("서울")
                .openTime(LocalTime.of(0, 0))
                .closeTime(LocalTime.of(23, 59))
                .status(BranchStatus.OPERATING)
                .build();
        floor = FloorEntity.builder()
                .floorId(10L)
                .branch(branch)
                .floorName("B1")
                .floorOrder(1)
                .floorType(FloorType.NORMAL)
                .active(true)
                .build();
        zone = new ZoneEntity(floor, "A", "A구역");
        ReflectionTestUtils.setField(zone, "zoneId", 100L);

        policy = FeePolicyEntity.builder()
                .branch(branch)
                .graceFreeMinutes(30)
                .unitMinutes(10)
                .unitPrice(1000)
                .dailyMax(30000)
                .exitGraceMinutes(15)
                .memberFreeMinutes(60)
                .vipFreeMinutes(120)
                .build();
        when(feePolicyRepository.findByBranch_BranchId(1L)).thenReturn(Optional.of(policy));
        when(paymentRepository.findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(anyLong(), any()))
                .thenReturn(Optional.empty());
        when(parkingRecordRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(vehicleRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(seatRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void feeAdapterAppliesGraceMemberVipDailyCapPaidDeductionAndExitGrace() {
        VehicleEntity vehicle = newVehicle(1L, "12가3456", null);
        MemberEntity normalMember = newMember(10L, MemberGrade.NORMAL);
        MemberEntity vipMember = newMember(11L, MemberGrade.VIP);

        LocalDateTime entry = LocalDateTime.of(2026, 12, 26, 10, 0, 0);
        ParkingRecordEntity record = newRecord(501L, vehicle, null, entry, RecordStatus.EXITING);

        // 1) 회차 무료 (30분 이하 -> 0원 FREE)
        when(paymentRepository.sumDoneAmount(501L)).thenReturn(0);
        var graceRes = feeAdapter.calculateAt(record, null, entry.plusMinutes(25));
        assertThat(graceRes.totalFee()).isZero();
        assertThat(graceRes.amountDue()).isZero();
        assertThat(graceRes.feeDto().getPaymentState()).isEqualTo(PaymentState.FREE);

        // 2) 일반 회원 120분 주차 -> 60분 무료 + 60분 과금 = 6,000원
        var normalRes = feeAdapter.calculateAt(record, normalMember, entry.plusMinutes(120));
        assertThat(normalRes.totalFee()).isEqualTo(6000);
        assertThat(normalRes.amountDue()).isEqualTo(6000);
        assertThat(normalRes.feeDto().getFreeMinutes()).isEqualTo(60L);

        // 3) VIP 회원 120분 주차 -> 120분 무료 = 0원
        var vipRes = feeAdapter.calculateAt(record, vipMember, entry.plusMinutes(120));
        assertThat(vipRes.totalFee()).isZero();
        assertThat(vipRes.feeDto().getFreeMinutes()).isEqualTo(120L);

        // 4) 일 최대 요금 상한 (10시간 = 600분, 비회원 -> 60,000원 대신 일 최대 30,000원)
        var capRes = feeAdapter.calculateAt(record, null, entry.plusHours(10));
        assertThat(capRes.totalFee()).isEqualTo(30000);

        // 5) 기결제 2,000원 차감 (일반회원 120분 = 총 6,000원 - 2,000원 = 4,000원)
        when(paymentRepository.sumDoneAmount(501L)).thenReturn(2000);
        var partialPaid = feeAdapter.calculateAt(record, normalMember, entry.plusMinutes(120));
        assertThat(partialPaid.totalFee()).isEqualTo(6000);
        assertThat(partialPaid.amountDue()).isEqualTo(4000);
        assertThat(partialPaid.feeDto().getPaymentState()).isEqualTo(PaymentState.UNPAID);

        // 6) 출차 유예 시간(15분 이내): 이전 결제 paidUntil(11:30)로 3,000원 결제 후 11:40 스캔 -> 추가 요금 0원 PAID
        PaymentEntity prevDone = PaymentEntity.builder()
                .orderId("CHAGOK-PREV")
                .orderName("이전 결제")
                .record(record)
                .member(normalMember)
                .amount(3000)
                .paidUntil(entry.plusMinutes(90))
                .status(PaymentStatus.DONE)
                .build();
        when(paymentRepository.sumDoneAmount(501L)).thenReturn(3000);
        when(paymentRepository.findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(501L, PaymentStatus.DONE))
                .thenReturn(Optional.of(prevDone));
        var withinGrace = feeAdapter.calculateAt(record, normalMember, entry.plusMinutes(100));
        assertThat(withinGrace.effectiveCalcAt()).isEqualTo(entry.plusMinutes(90));
        assertThat(withinGrace.totalFee()).isEqualTo(3000);
        assertThat(withinGrace.amountDue()).isZero();
        assertThat(withinGrace.feeDto().getPaymentState()).isEqualTo(PaymentState.PAID);
    }

    @Test
    void appQuoteUsesRealTimeFeeCalculationAndReflectsElapsedTimeAndPartialPayments() {
        VehicleEntity vehicle = newVehicle(2L, "34나5678", null);
        MemberEntity member = newMember(20L, MemberGrade.NORMAL);
        LocalDateTime entry = LocalDateTime.of(2026, 12, 26, 10, 0, 0);
        LocalDateTime at1140 = LocalDateTime.of(2026, 12, 26, 11, 40, 0); // 100분 - 60분 무료 = 4,000원
        ParkingRecordEntity record = newRecord(502L, vehicle, null, entry, RecordStatus.EXITING);

        when(paymentRepository.sumDoneAmount(502L)).thenReturn(0);

        FeeDto feeNow = integrationService.quoteForApp(record, member, at1140);
        assertThat(feeNow.getAmount()).isEqualTo(4000);
        assertThat(feeNow.getCalculatedAt()).isEqualTo(at1140);
        assertThat(feeNow.getPaymentState()).isEqualTo(PaymentState.UNPAID);

        // 시간이 경과하면 실시간 기준 시각(twoHoursLater)으로 재계산됨
        LocalDateTime twoHoursLater = at1140.plusHours(2); // 220분 - 60분 무료 = 16,000원
        FeeDto laterFee = integrationService.quoteForApp(record, member, twoHoursLater);
        assertThat(laterFee.getCalculatedAt()).isEqualTo(twoHoursLater);
        assertThat(laterFee.getAmount()).isEqualTo(16000);

        // 기결제 4,000원이 있으면 차감된 금액만 반환
        when(paymentRepository.sumDoneAmount(502L)).thenReturn(4000);
        FeeDto afterPartial = integrationService.quoteForApp(record, member, twoHoursLater);
        assertThat(afterPartial.getAmount()).isEqualTo(12000);
    }

    @Test
    void appPaymentDoneAutoExitsEnteredParkedAndExitingWithoutScanSessionAndUsesApprovedAt() {
        MemberEntity member = newMember(30L, MemberGrade.NORMAL);
        LocalDateTime entry = LocalDateTime.of(2026, 12, 26, 9, 0, 0);
        LocalDateTime approvedAt = LocalDateTime.of(2026, 12, 26, 10, 30, 0);

        // 1) ENTERED (주차면 없음, 스캔 세션 없음)
        VehicleEntity vEntered = newVehicle(31L, "11가1111", null);
        ParkingRecordEntity rEntered = newRecord(601L, vEntered, null, entry, RecordStatus.ENTERED);
        setupPaymentDoneMocks(rEntered, vEntered, member, null, 3000);
        PaymentEntity pEntered = donePayment("ORD-1", rEntered, member, 3000, approvedAt);

        AutoExitOutcome o1 = integrationService.onPaymentConfirmed(pEntered);
        assertThat(o1.exited()).isTrue();
        assertThat(rEntered.getStatus()).isEqualTo(RecordStatus.EXITED);
        assertThat(rEntered.getExitTime()).isEqualTo(approvedAt);
        assertThat(rEntered.getPaymentState()).isEqualTo(PaymentState.PAID);

        // 2) PARKED (주차면 점유 해제 + vehicle.seat 해제 + record.seat 과거 이력 보존)
        SeatEntity seat = newSeat(701L, "A-01", OccupancyStatus.OCCUPIED);
        VehicleEntity vParked = newVehicle(32L, "22나2222", seat);
        ParkingRecordEntity rParked = newRecord(602L, vParked, seat, entry, RecordStatus.PARKED);
        setupPaymentDoneMocks(rParked, vParked, member, seat, 3000);
        when(parkingRecordRepository.findOpenRecordsBySeat(701L)).thenReturn(List.of(rParked));
        when(vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(701L, 32L)).thenReturn(false);
        PaymentEntity pParked = donePayment("ORD-2", rParked, member, 3000, approvedAt);

        AutoExitOutcome o2 = integrationService.onPaymentConfirmed(pParked);
        assertThat(o2.exited()).isTrue();
        assertThat(rParked.getStatus()).isEqualTo(RecordStatus.EXITED);
        assertThat(rParked.getExitTime()).isEqualTo(approvedAt);
        assertThat(rParked.getSeat()).isSameAs(seat); // 과거 위치 이력 보존
        assertThat(vParked.getSeat()).isNull(); // 현재 차량 주차면 연결 해제
        assertThat(seat.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY); // 점유 해제

        // 3) EXITING
        SeatEntity oldSeat = newSeat(702L, "A-02", OccupancyStatus.EMPTY);
        VehicleEntity vExiting = newVehicle(33L, "33다3333", null);
        ParkingRecordEntity rExiting = newRecord(603L, vExiting, oldSeat, entry, RecordStatus.EXITING);
        setupPaymentDoneMocks(rExiting, vExiting, member, oldSeat, 3000);
        PaymentEntity pExiting = donePayment("ORD-3", rExiting, member, 3000, approvedAt);

        AutoExitOutcome o3 = integrationService.onPaymentConfirmed(pExiting);
        assertThat(o3.exited()).isTrue();
        assertThat(rExiting.getStatus()).isEqualTo(RecordStatus.EXITED);
        assertThat(rExiting.getExitTime()).isEqualTo(approvedAt);
        assertThat(rExiting.getSeat()).isSameAs(oldSeat);
        verify(eventPublisher).publishEvent(new NagagiRecordStateChangedEvent(603L, 1L, "PAYMENT_DONE_AUTO_EXIT"));
    }

    @Test
    void failedProcessingReadyCanceledDoNotAutoExit() {
        MemberEntity member = newMember(40L, MemberGrade.NORMAL);
        VehicleEntity vehicle = newVehicle(41L, "44라4444", null);
        ParkingRecordEntity record = newRecord(
                610L, vehicle, null, LocalDateTime.of(2026, 12, 26, 10, 0, 0), RecordStatus.PARKED);

        for (PaymentStatus nonDone : List.of(
                PaymentStatus.READY, PaymentStatus.PROCESSING, PaymentStatus.FAILED, PaymentStatus.CANCELED)) {
            PaymentEntity payment = PaymentEntity.builder()
                    .orderId("ORD-" + nonDone.name())
                    .orderName("test")
                    .record(record)
                    .member(member)
                    .amount(3000)
                    .paidUntil(LocalDateTime.of(2026, 12, 26, 11, 30, 0))
                    .status(nonDone)
                    .build();
            AutoExitOutcome outcome = integrationService.onPaymentConfirmed(payment);
            assertThat(outcome.exited()).isFalse();
            assertThat(record.getStatus()).isEqualTo(RecordStatus.PARKED);
            assertThat(record.getExitTime()).isNull();
        }
        verify(domainQueryRepository, never()).findRecordByIdForUpdate(anyLong());
    }

    @Test
    void recoveryDoneAutoExitsAndProtectsSeatNowOccupiedByAnotherVehicle() {
        MemberEntity memberA = newMember(50L, MemberGrade.NORMAL);
        LocalDateTime entry = LocalDateTime.of(2026, 12, 26, 9, 0, 0);
        LocalDateTime approvedAt = LocalDateTime.of(2026, 12, 26, 11, 0, 0);

        // 주차면 S1은 과거 차량 A의 기록(recordA.seat)이지만 현재는 다른 차량 B가 점유 중
        SeatEntity sharedSeat = newSeat(801L, "A-10", OccupancyStatus.OCCUPIED);
        VehicleEntity vehicleA = newVehicle(51L, "55마5555", null);
        VehicleEntity vehicleB = newVehicle(52L, "66바6666", sharedSeat);
        ParkingRecordEntity recordA = newRecord(620L, vehicleA, sharedSeat, entry, RecordStatus.PARKED);
        ParkingRecordEntity recordB = newRecord(621L, vehicleB, sharedSeat, entry.plusMinutes(50), RecordStatus.PARKED);

        setupPaymentDoneMocks(recordA, vehicleA, memberA, sharedSeat, 6000);
        when(parkingRecordRepository.findOpenRecordsBySeat(801L)).thenReturn(List.of(recordA, recordB));
        when(vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(801L, 51L)).thenReturn(true);

        // 복구 경로 시뮬레이션: PROCESSING -> markDone -> onPaymentConfirmed
        PaymentEntity recovering = PaymentEntity.builder()
                .orderId("ORD-RECOVER")
                .orderName("복구 결제")
                .record(recordA)
                .member(memberA)
                .amount(6000)
                .paidUntil(approvedAt)
                .status(PaymentStatus.PROCESSING)
                .build();
        recovering.markDone("toss-key-1", approvedAt);

        AutoExitOutcome outcome = integrationService.onPaymentConfirmed(recovering);
        assertThat(outcome.exited()).isTrue();
        assertThat(recordA.getStatus()).isEqualTo(RecordStatus.EXITED);
        assertThat(recordA.getExitTime()).isEqualTo(approvedAt);
        assertThat(recordA.getSeat()).isSameAs(sharedSeat); // 과거 이력 보존
        // 다른 차량 B가 점유 중인 주차면은 절대 EMPTY로 바꾸지 않음
        assertThat(sharedSeat.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(vehicleB.getSeat()).isSameAs(sharedSeat);

        // 이미 출차된 기록에 재호출(중복 복구/경합)해도 exitTime 변경 없이 멱등 반환
        PaymentEntity duplicateDone = donePayment("ORD-RECOVER-2", recordA, memberA, 6000, approvedAt.plusMinutes(5));
        AutoExitOutcome dup = integrationService.onPaymentConfirmed(duplicateDone);
        assertThat(dup.exited()).isFalse();
        assertThat(dup.alreadyExited()).isTrue();
        assertThat(recordA.getExitTime()).isEqualTo(approvedAt);
    }

    private void setupPaymentDoneMocks(
            ParkingRecordEntity record,
            VehicleEntity vehicle,
            MemberEntity member,
            SeatEntity seat,
            int totalPaid) {
        when(domainQueryRepository.findRecordByIdForUpdate(record.getRecordId())).thenReturn(Optional.of(record));
        when(vehicleRepository.findByIdForUpdate(vehicle.getVehicleId())).thenReturn(Optional.of(vehicle));
        if (seat != null) {
            when(seatRepository.findByIdForUpdate(seat.getSeatId())).thenReturn(Optional.of(seat));
        }
        when(paymentRepository.sumDoneAmount(record.getRecordId())).thenReturn(totalPaid);
        when(domainQueryRepository.findApprovedRegistersByVehicleId(vehicle.getVehicleId()))
                .thenReturn(List.of(new RegisterEntity(member, vehicle)));
    }

    private PaymentEntity donePayment(
            String orderId, ParkingRecordEntity record, MemberEntity member, int amount, LocalDateTime approvedAt) {
        PaymentEntity p = PaymentEntity.builder()
                .orderId(orderId)
                .orderName("차곡 요금")
                .record(record)
                .member(member)
                .amount(amount)
                .paidUntil(approvedAt)
                .status(PaymentStatus.READY)
                .build();
        p.markDone("pk-" + orderId, approvedAt);
        return p;
    }

    private VehicleEntity newVehicle(Long id, String plate, SeatEntity seat) {
        VehicleEntity v = new VehicleEntity(plate, null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(v, "vehicleId", id);
        v.changeParkingSeat(seat);
        return v;
    }

    private MemberEntity newMember(Long id, MemberGrade grade) {
        MemberEntity m = MemberEntity.builder()
                .loginId("user-" + id)
                .password("pw")
                .name("회원" + id)
                .phone("010-0000-0000")
                .grade(grade)
                .status(MemberStatus.ACTIVE)
                .build();
        ReflectionTestUtils.setField(m, "memberId", id);
        return m;
    }

    private SeatEntity newSeat(Long id, String seatNo, OccupancyStatus status) {
        SeatEntity s = new SeatEntity(zone, seatNo, SeatType.NORMAL);
        ReflectionTestUtils.setField(s, "seatId", id);
        s.updateOccupancy(status, LocalDateTime.of(2026, 12, 26, 9, 0, 0));
        return s;
    }

    private ParkingRecordEntity newRecord(
            Long id, VehicleEntity vehicle, SeatEntity seat, LocalDateTime entryTime, RecordStatus status) {
        ParkingRecordEntity r = ParkingRecordEntity.builder()
                .branch(branch)
                .vehicle(vehicle)
                .seat(seat)
                .entryTime(entryTime)
                .exitTime(null)
                .status(status)
                .build();
        ReflectionTestUtils.setField(r, "recordId", id);
        return r;
    }
}
