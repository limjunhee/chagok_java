package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;

import com.example.chagok.ChagokApplication;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.dto.WookExitDtos.UndoRequest;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookExitSessionEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookExitSessionRepository;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookExitPersistenceService.ApplyDepartureCommand;
import com.example.chagok.admin.service.WookExitPersistenceService.AuthorizedExitZoneSnapshot;
import com.example.chagok.admin.service.WookExitPersistenceService.SessionMilestoneUpdate;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_seat.service.SeatService;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

import tools.jackson.databind.json.JsonMapper;

/**
 * 격리된 PostgreSQL 테스트 DB(WOOK_PARKING_ONLY_TEST_DB_URL)에서
 * wook_exit_migration.sql 멱등 실행, EXITING 제약조건, 현재 점유/미출차 조회 분리,
 * 자동 이탈 반영, 단건 되돌리기를 실제 DB로 검증합니다.
 */
@EnabledIfEnvironmentVariable(named = "WOOK_PARKING_ONLY_TEST_DB_URL", matches = ".+")
class WookExitRealDbVerificationTest {

    @Test
    void verifiesMigrationExitingOccupancyCompatibilityApplyAndUndoOnRealPostgreSql() throws Exception {
        String testDbUrl = System.getenv("WOOK_PARKING_ONLY_TEST_DB_URL");
        assertThat(testDbUrl).doesNotEndWith("/chagok");

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + testDbUrl,
                "--app.plate-api.base-url=http://127.0.0.1:1",
                "--app.toss.mock=true",
                "--app.push.firebase.project-id=",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")) {

            DataSource dataSource = ctx.getBean(DataSource.class);
            String migrationSql = new ClassPathResource("sql/wook_exit_migration.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute(migrationSql);
                st.execute(migrationSql); // 멱등 재실행 검증
            }

            BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
            AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
            FloorRepository floorRepo = ctx.getBean(FloorRepository.class);
            ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
            SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
            VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
            ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);
            WookZoneLayoutV2Repository layoutRepo = ctx.getBean(WookZoneLayoutV2Repository.class);
            WookParkingOnlyRepository parkingOnlyRepo = ctx.getBean(WookParkingOnlyRepository.class);
            WookExitPersistenceService exitPersistence = ctx.getBean(WookExitPersistenceService.class);
            WookExitSessionRepository exitSessionRepo = ctx.getBean(WookExitSessionRepository.class);
            SeatService seatService = ctx.getBean(SeatService.class);
            JsonMapper jsonMapper = ctx.getBean(JsonMapper.class);

            String sfx = UUID.randomUUID().toString().substring(0, 4);
            BranchEntity branch = branchRepo.saveAndFlush(BranchEntity.builder()
                    .branchCode("EXT" + sfx).name("출차테스트점")
                    .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0))
                    .status(BranchStatus.OPERATING).build());
            AdminEntity admin = adminRepo.saveAndFlush(AdminEntity.builder()
                    .branch(branch).name("출차관리자").loginId("wook_exit_" + sfx).password("x").build());
            LoginUser adminUser = new LoginUser(admin.getAdminId(), LoginUser.ROLE_ADMIN);

            FloorEntity floor = floorRepo.saveAndFlush(FloorEntity.builder()
                    .branch(branch).floorName("B1").floorOrder(-1).floorType(FloorType.NORMAL).active(true).build());
            ZoneEntity zone = zoneRepo.saveAndFlush(new ZoneEntity(floor, "A", "A구역"));

            SeatEntity seat1 = new SeatEntity(zone, "A-01", SeatType.NORMAL);
            seat1.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 25, 19, 0));
            seat1 = seatRepo.saveAndFlush(seat1);

            SeatEntity seat2 = new SeatEntity(zone, "A-02", SeatType.NORMAL);
            seat2.updateOccupancy(OccupancyStatus.EMPTY, null);
            seat2 = seatRepo.saveAndFlush(seat2);

            layoutRepo.saveAndFlush(WookZoneLayoutV2Entity.builder()
                    .zoneId(zone.getZoneId())
                    .referenceWidth(800)
                    .referenceHeight(720)
                    .seatsJson(String.format("""
                            [
                              {"seat_id":%d,"seat_no":"A-01","canonical_no":"01","polygon":[[0.1,0.2],[0.3,0.2],[0.3,0.4],[0.1,0.4]]},
                              {"seat_id":%d,"seat_no":"A-02","canonical_no":"02","polygon":[[0.4,0.2],[0.6,0.2],[0.6,0.4],[0.4,0.4]]}
                            ]
                            """, seat1.getSeatId(), seat2.getSeatId()))
                    .revision(1L)
                    .build());

            VehicleEntity car1 = vehicleRepo.saveAndFlush(new VehicleEntity("77가" + sfx, null, VehicleType.NORMAL));
            parkingOnlyRepo.updateVehicleSeat(car1.getVehicleId(), seat1, LocalDateTime.of(2026, 12, 25, 19, 0));

            ParkingRecordEntity parked = recordRepo.saveAndFlush(ParkingRecordEntity.builder()
                    .branch(branch).seat(seat1).vehicle(car1)
                    .entryTime(LocalDateTime.of(2026, 12, 25, 19, 0))
                    .exitTime(null).status(RecordStatus.PARKED).paymentState(PaymentState.UNPAID).build());

            // 1) Initial snapshot includes seat1 (PARKED) and seat2 (EMPTY)
            AuthorizedExitZoneSnapshot snap = exitPersistence.loadInitialZoneSnapshot(adminUser, zone.getZoneId());
            assertThat(snap.parkedSeatsBySeatId()).containsOnlyKeys(seat1.getSeatId());

            String sessionId = UUID.randomUUID().toString();
            exitPersistence.createSessionRecord(
                    sessionId, snap, jsonMapper.writeValueAsString(snap.exitContext()),
                    null, null, 0L, null);

            long remainingBefore = seatService.getRemainingSeats(branch.getBranchId());

            // 2) Apply seat departure -> PARKED->EXITING, OCCUPIED->EMPTY, vehicle.seat->NULL
            var applied = exitPersistence.applySeatDeparted(new ApplyDepartureCommand(
                    sessionId, branch.getBranchId(), floor.getFloorId(), zone.getZoneId(),
                    "v-1", "t-1", 10L, "seq:10:rec:" + parked.getRecordId(),
                    parked.getRecordId(), car1.getVehicleId(), seat1.getSeatId(), 3000L, null));
            assertThat(applied.applied()).isTrue();
            String eventId = applied.log().getEventId();

            // Verify DB state & compatibility:
            ParkingRecordEntity afterApplyRec = recordRepo.findById(parked.getRecordId()).orElseThrow();
            SeatEntity afterApplySeat = seatRepo.findById(seat1.getSeatId()).orElseThrow();
            VehicleEntity afterApplyCar = vehicleRepo.findById(car1.getVehicleId()).orElseThrow();

            assertThat(afterApplyRec.getStatus()).isEqualTo(RecordStatus.EXITING);
            assertThat(afterApplyRec.getExitTime()).isNull();
            assertThat(afterApplyRec.getSeat().getSeatId()).isEqualTo(seat1.getSeatId()); // historical preserved
            assertThat(afterApplySeat.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
            assertThat(afterApplyCar.getSeat()).isNull();

            // Empty seat counts increased, physical occupancy queries exclude EXITING,
            // while vehicle open-record queries STILL include EXITING for final exit!
            assertThat(seatService.getRemainingSeats(branch.getBranchId())).isEqualTo(remainingBefore + 1);
            assertThat(recordRepo.findOpenRecordsBySeat(seat1.getSeatId())).isEmpty();
            assertThat(parkingOnlyRepo.existsOpenRecordBySeatId(seat1.getSeatId())).isFalse();
            assertThat(parkingOnlyRepo.findOpenRecordSeatIdsByZoneId(zone.getZoneId())).doesNotContain(seat1.getSeatId());
            assertThat(recordRepo.findOpenRecords(branch.getBranchId(), car1.getVehicleId())).hasSize(1);
            assertThat(recordRepo.findOpenRecordsByVehicles(List.of(car1.getVehicleId()))).hasSize(1);

            // Re-running initial snapshot now excludes EXITING record on seat1!
            AuthorizedExitZoneSnapshot snapAfter = exitPersistence.loadInitialZoneSnapshot(adminUser, zone.getZoneId());
            assertThat(snapAfter.parkedSeatsBySeatId()).isEmpty();

            // 3) Undo forbidden while VALIDATING/ANALYZING, allowed after COMPLETED
            assertThatThrownBy(() -> exitPersistence.undoAppliedEvent(
                    adminUser, sessionId, eventId, new UndoRequest(UUID.randomUUID().toString(), 1), false))
                    .isInstanceOf(WookExitException.class);

            exitPersistence.updateSessionMilestone(new SessionMilestoneUpdate(
                    sessionId, WookExitSessionEntity.STATUS_COMPLETED, null, 10, 10, 3000L, 3000L, 10L,
                    true, null, null, null, null, null, true));

            String undoReqId = UUID.randomUUID().toString();
            var undoRes = exitPersistence.undoAppliedEvent(
                    adminUser, sessionId, eventId, new UndoRequest(undoReqId, 1), false);
            assertThat(undoRes.newlyUndone()).isTrue();
            assertThat(undoRes.response().applyStatus()).isEqualTo("UNDONE");

            ParkingRecordEntity afterUndoRec = recordRepo.findById(parked.getRecordId()).orElseThrow();
            SeatEntity afterUndoSeat = seatRepo.findById(seat1.getSeatId()).orElseThrow();
            VehicleEntity afterUndoCar = vehicleRepo.findById(car1.getVehicleId()).orElseThrow();
            assertThat(afterUndoRec.getStatus()).isEqualTo(RecordStatus.PARKED);
            assertThat(afterUndoRec.getExitTime()).isNull();
            assertThat(afterUndoSeat.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
            assertThat(afterUndoCar.getSeat().getSeatId()).isEqualTo(seat1.getSeatId());

            // Session row persists in PostgreSQL
            assertThat(exitSessionRepo.findById(sessionId)).isPresent();
        }
    }
}
