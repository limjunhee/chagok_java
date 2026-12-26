package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.CreateRecipientSetRequest;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.CreateSendRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.DetectedSeatItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ImageSize;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutRequest;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookBulkNoticeRepository;
import com.example.chagok.admin.repository.WookParkingManagementRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookExitPersistenceService.ManualDepartureCommand;
import com.example.chagok.admin.service.WookSeatPhotoAnalysisClient.PythonPhotoAnalysisResult;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.model.entity.PushSendLogEntity;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.repository.PushSendLogRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.MemberPushInstallationService;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

import tools.jackson.databind.json.JsonMapper;

class WookSimplifiedFeaturesTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final Clock fixedClock = Clock.fixed(
            LocalDateTime.of(2026, 12, 26, 15, 0, 0).atZone(SEOUL).toInstant(), SEOUL);

    @Test
    void bulkNoticeSendsToMultipleMembersConcurrentlyAndLogsToSinglePushSendLogTable() {
        AccessChecker accessChecker = mock(AccessChecker.class);
        WookBulkNoticeRepository noticeRepo = mock(WookBulkNoticeRepository.class);
        MemberRepository memberRepo = mock(MemberRepository.class);
        PushInstallationRepository installRepo = mock(PushInstallationRepository.class);
        PushSendLogRepository pushLogRepo = mock(PushSendLogRepository.class);
        MemberPushInstallationService pushService = mock(MemberPushInstallationService.class);

        BranchEntity branch = branch();
        AdminEntity admin = admin(branch);
        LoginUser login = new LoginUser(1L, LoginUser.ROLE_ADMIN);
        when(accessChecker.findAdmin(login)).thenReturn(admin);
        when(pushService.isPushEnabled()).thenReturn(true);

        MemberEntity m1 = member(10L, "u1", "회원1");
        MemberEntity m2 = member(20L, "u2", "회원2");
        UUID inst1 = UUID.randomUUID();
        UUID inst2 = UUID.randomUUID();
        PushInstallationEntity d1 = PushInstallationEntity.builder()
                .installationId(inst1).memberId(10L).platform(Platform.ANDROID).fid("fid-1").updatedAt(Instant.now()).build();
        PushInstallationEntity d2 = PushInstallationEntity.builder()
                .installationId(inst2).memberId(20L).platform(Platform.WEB).fid("fid-2").updatedAt(Instant.now()).build();

        when(noticeRepo.findMembersByIds(List.of(10L, 20L))).thenReturn(List.of(m1, m2));
        when(noticeRepo.findAllInstallationsByMemberIds(List.of(10L, 20L))).thenReturn(List.of(d1, d2));
        when(memberRepo.findById(10L)).thenReturn(Optional.of(m1));
        when(memberRepo.findById(20L)).thenReturn(Optional.of(m2));
        when(installRepo.findById(inst1)).thenReturn(Optional.of(d1));
        when(installRepo.findById(inst2)).thenReturn(Optional.of(d2));
        when(pushService.dispatchRawMessage(any(), anyString(), anyString()))
                .thenReturn(FirebasePushSender.SendResult.ACCEPTED);

        List<PushSendLogEntity> savedLogs = new ArrayList<>();
        when(pushLogRepo.saveAndFlush(any())).thenAnswer(inv -> {
            PushSendLogEntity e = inv.getArgument(0);
            synchronized (savedLogs) {
                savedLogs.add(e);
            }
            return e;
        });

        WookBulkNoticeService service = new WookBulkNoticeService(
                accessChecker, noticeRepo, memberRepo, installRepo, pushLogRepo, pushService, fixedClock);
        try {
            var setResp = service.createRecipientSet(login,
                    new CreateRecipientSetRequest("EXPLICIT", List.of(10L, 20L), null, "ALL", "ALL", null));
            assertThat(setResp.selectedMemberCount()).isEqualTo(2);
            assertThat(setResp.targetDeviceCount()).isEqualTo(2);

            var sendResp = service.createSend(login,
                    new CreateSendRequest(UUID.randomUUID().toString(), setResp.recipientSetId(), "공지 제목", "공지 내용"));
            assertThat(sendResp.state()).isEqualTo("COMPLETED");
            assertThat(savedLogs).hasSize(2);
            assertThat(savedLogs).allMatch(l ->
                    PushSendLogEntity.TYPE_NOTICE.equals(l.getMessageType())
                            && PushSendLogEntity.STATUS_ACCEPTED.equals(l.getStatus())
                            && sendResp.sendId().equals(l.getBatchId()));

            var statusResp = service.getSendStatus(login, sendResp.sendId(), 0, 10);
            assertThat(statusResp.acceptedDeviceCount()).isEqualTo(2);
            assertThat(statusResp.failedDeviceCount()).isZero();
        } finally {
            service.shutdown();
        }
    }

    @Test
    void seatPhotoModificationBlockedWhenAnyVehicleParkedAndAllowedWhenZoneEmpty() {
        AccessChecker accessChecker = mock(AccessChecker.class);
        ZoneRepository zoneRepo = mock(ZoneRepository.class);
        SeatRepository seatRepo = mock(SeatRepository.class);
        WookZoneLayoutV2Repository layoutRepo = mock(WookZoneLayoutV2Repository.class);
        WookParkingManagementRepository mgmtRepo = mock(WookParkingManagementRepository.class);
        WookSeatPhotoAnalysisClient analysisClient = mock(WookSeatPhotoAnalysisClient.class);
        NotificationService notifService = mock(NotificationService.class);

        BranchEntity branch = branch();
        AdminEntity admin = admin(branch);
        FloorEntity floor = floor(branch);
        ZoneEntity zone = zone(floor);
        LoginUser login = new LoginUser(1L, LoginUser.ROLE_ADMIN);
        when(accessChecker.findAdmin(login)).thenReturn(admin);
        when(zoneRepo.findById(100L)).thenReturn(Optional.of(zone));
        when(mgmtRepo.findZoneByIdForUpdate(100L)).thenReturn(Optional.of(zone));

        SeatEntity oldSeat = new SeatEntity(zone, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(oldSeat, "seatId", 1001L);
        oldSeat.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 26, 10, 0));

        DetectedSeatItem detected = new DetectedSeatItem(
                "d-1", "A-01", "left", List.of(List.of(0.0, 0.0), List.of(100.0, 0.0), List.of(100.0, 100.0)),
                "EMPTY", 0.95);
        when(analysisClient.analyze(any(), anyString(), anyString(), anyString(), anyLong(), anyString()))
                .thenReturn(new PythonPhotoAnalysisResult(new ImageSize(800, 600), List.of(detected)));
        when(seatRepo.findAllByZone_ZoneId(100L)).thenReturn(List.of(oldSeat));
        when(mgmtRepo.findActiveSeatsByZoneForUpdate(100L)).thenReturn(List.of(oldSeat));
        when(mgmtRepo.findOpenRecordsBySeatIds(anyList())).thenReturn(List.of());
        when(mgmtRepo.findVehiclesPointingToSeats(anyList())).thenReturn(List.of());

        WookSeatPhotoReplacementService service = new WookSeatPhotoReplacementService(
                accessChecker, zoneRepo, seatRepo, layoutRepo, mgmtRepo, analysisClient,
                notifService, JsonMapper.builder().build(), fixedClock, 20 * 1024 * 1024L);

        MockMultipartFile img = new MockMultipartFile("file", "zone.jpg", "image/jpeg", new byte[]{1, 2, 3});
        var analysis = service.analyzeZonePhoto(login, 100L, img, UUID.randomUUID().toString(), 0L);

        // 1) 주차 중인 면이 있으면 409 ZONE_NOT_EMPTY 차단
        assertThatThrownBy(() -> service.replaceZoneLayout(login, 100L,
                new ReplaceLayoutRequest(UUID.randomUUID().toString(), analysis.analysisId(), 0L, List.of())))
                .isInstanceOf(WookAdminApiException.class)
                .extracting(e -> ((WookAdminApiException) e).getCode())
                .isEqualTo("ZONE_NOT_EMPTY");

        // 2) 구역이 완전히 비어 있으면 기존 면 삭제 후 신규 생성 + parking_zone_layout 저장 성공
        oldSeat.updateOccupancy(OccupancyStatus.EMPTY, LocalDateTime.of(2026, 12, 26, 11, 0));
        when(seatRepo.saveAllAndFlush(anyList())).thenAnswer(inv -> {
            List<SeatEntity> list = inv.getArgument(0);
            long id = 2000L;
            for (SeatEntity s : list) {
                ReflectionTestUtils.setField(s, "seatId", ++id);
            }
            return list;
        });
        when(layoutRepo.findById(100L)).thenReturn(Optional.empty());
        when(layoutRepo.saveAndFlush(any(WookZoneLayoutV2Entity.class))).thenAnswer(inv -> inv.getArgument(0));

        var replaced = service.replaceZoneLayout(login, 100L,
                new ReplaceLayoutRequest(UUID.randomUUID().toString(), analysis.analysisId(), 0L, List.of()));
        assertThat(replaced.addedCount()).isEqualTo(1);
        assertThat(replaced.retiredCount()).isEqualTo(1);
        verify(seatRepo, times(1)).deleteAll(List.of(oldSeat));
    }

    @SuppressWarnings("unchecked")
    @Test
    void wookExitManualSaveTransitionsParkedToExitingAndEmptyWithoutExitTables() {
        AccessChecker accessChecker = mock(AccessChecker.class);
        ZoneRepository zoneRepo = mock(ZoneRepository.class);
        SeatRepository seatRepo = mock(SeatRepository.class);
        VehicleRepository vehicleRepo = mock(VehicleRepository.class);
        ParkingRecordRepository recordRepo = mock(ParkingRecordRepository.class);
        WookZoneLayoutV2Repository layoutRepo = mock(WookZoneLayoutV2Repository.class);
        WookParkingManagementRepository mgmtRepo = mock(WookParkingManagementRepository.class);
        ObjectProvider<NotificationService> notifProvider = mock(ObjectProvider.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        BranchEntity branch = branch();
        FloorEntity floor = floor(branch);
        ZoneEntity zone = zone(floor);
        SeatEntity seat = new SeatEntity(zone, "A-01", SeatType.NORMAL);
        ReflectionTestUtils.setField(seat, "seatId", 500L);
        seat.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 26, 12, 0));

        VehicleEntity vehicle = new VehicleEntity("12가3456", null, VehicleType.NORMAL);
        ReflectionTestUtils.setField(vehicle, "vehicleId", 600L);
        vehicle.changeParkingSeat(seat);

        ParkingRecordEntity record = ParkingRecordEntity.builder()
                .branch(branch).vehicle(vehicle).seat(seat)
                .entryTime(LocalDateTime.of(2026, 12, 26, 12, 0))
                .exitTime(null).status(RecordStatus.PARKED).build();
        ReflectionTestUtils.setField(record, "recordId", 700L);

        when(vehicleRepo.findByIdForUpdate(600L)).thenReturn(Optional.of(vehicle));
        when(seatRepo.findByIdForUpdate(500L)).thenReturn(Optional.of(seat));
        when(mgmtRepo.findRecordByIdForUpdate(700L)).thenReturn(Optional.of(record));
        when(mgmtRepo.findVehiclesPointingToSeats(List.of(500L))).thenReturn(List.of(vehicle));
        when(recordRepo.findOpenRecordsBySeat(500L)).thenReturn(List.of(record));
        when(recordRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(seatRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(mgmtRepo.clearVehicleSeatIfMatching(anyLong(), anyLong(), any())).thenReturn(1);

        WookExitPersistenceService service = new WookExitPersistenceService(
                accessChecker, zoneRepo, seatRepo, vehicleRepo, recordRepo, layoutRepo,
                mgmtRepo, notifProvider, publisher, JsonMapper.builder().build(), fixedClock);

        var res = service.saveManualDeparture(new ManualDepartureCommand(
                "sess-1", 1L, 10L, 100L, 700L, 600L, 500L));

        assertThat(res.seatNo()).isEqualTo("A-01");
        assertThat(record.getStatus()).isEqualTo(RecordStatus.EXITING);
        assertThat(record.getExitTime()).isNull();
        assertThat(record.getSeat()).isSameAs(seat);
        assertThat(seat.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        verify(publisher).publishEvent(any(WookExitSeatAvailableEvent.class));
    }

    private BranchEntity branch() {
        return BranchEntity.builder()
                .branchId(1L).branchCode("GN").name("강남점").address("서울")
                .openTime(LocalTime.of(0, 0)).closeTime(LocalTime.of(23, 59))
                .status(BranchStatus.OPERATING).build();
    }

    private AdminEntity admin(BranchEntity branch) {
        AdminEntity a = AdminEntity.builder().branch(branch).loginId("admin1").password("pw").name("관리자").build();
        ReflectionTestUtils.setField(a, "adminId", 1L);
        return a;
    }

    private FloorEntity floor(BranchEntity branch) {
        return FloorEntity.builder()
                .floorId(10L).branch(branch).floorName("B1").floorOrder(1)
                .floorType(FloorType.NORMAL).active(true).build();
    }

    private ZoneEntity zone(FloorEntity floor) {
        ZoneEntity z = new ZoneEntity(floor, "A", "A구역");
        ReflectionTestUtils.setField(z, "zoneId", 100L);
        return z;
    }

    private MemberEntity member(Long id, String loginId, String name) {
        MemberEntity m = MemberEntity.builder()
                .loginId(loginId).password("pw").name(name).phone("010-0000-0000")
                .grade(MemberGrade.NORMAL).status(MemberStatus.ACTIVE).build();
        ReflectionTestUtils.setField(m, "memberId", id);
        return m;
    }
}
