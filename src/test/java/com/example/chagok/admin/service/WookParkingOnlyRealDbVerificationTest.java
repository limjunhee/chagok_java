package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chagok.ChagokApplication;
import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.dto.WookParkingOnlyDtos.SeatListResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookParkingOnlyRepository;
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
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

/**
 * 별도 격리 테스트 PostgreSQL DB(WOOK_PARKING_ONLY_TEST_DB_URL)가 준비된 환경에서만 실행한다.
 * 운영/기본 chagok DB에는 실행하지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "WOOK_PARKING_ONLY_TEST_DB_URL", matches = ".+")
class WookParkingOnlyRealDbVerificationTest {

    @Test
    void verifiesRealPostgreSqlSeatLookupVehicleSeatIdUpdateBlocksAndFullTransactionRollback() {
        String testDbUrl = System.getenv("WOOK_PARKING_ONLY_TEST_DB_URL");
        assertThat(testDbUrl)
                .as("운영 DB(/chagok)가 아닌 별도 테스트 DB URL이어야 합니다.")
                .doesNotEndWith("/chagok");

        String suffix = UUID.randomUUID().toString().substring(0, 4);
        String newPlate = "91가" + suffix;
        String existingPlate = "92나" + suffix;
        String rollbackPlate = "93다" + suffix;

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + testDbUrl,
                "--app.plate-api.base-url=http://127.0.0.1:1",
                "--app.toss.mock=true",
                "--app.push.firebase.project-id=",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")) {

            WookParkingOnlyPersistenceService persistence = ctx.getBean(WookParkingOnlyPersistenceService.class);
            WookParkingOnlyRepository parkingOnlyRepo = ctx.getBean(WookParkingOnlyRepository.class);
            TransactionTemplate txTemplate = ctx.getBean(TransactionTemplate.class);
            BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
            AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
            FloorRepository floorRepo = ctx.getBean(FloorRepository.class);
            ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
            SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
            VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
            ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);

            BranchEntity branch1 = branchRepo.findById(1L).orElseGet(() -> branchRepo.saveAndFlush(
                    BranchEntity.builder().branchCode("GN001").name("강남점")
                            .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0))
                            .status(BranchStatus.OPERATING).build()));
            BranchEntity branch2 = branchRepo.findById(2L).orElseGet(() -> branchRepo.saveAndFlush(
                    BranchEntity.builder().branchCode("PG002").name("판교점")
                            .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0))
                            .status(BranchStatus.OPERATING).build()));
            assertThat(branch1.getBranchId()).isEqualTo(1L);
            assertThat(branch2.getBranchId()).isEqualTo(2L);

            AdminEntity admin = adminRepo.saveAndFlush(AdminEntity.builder()
                    .branch(branch1).name("테스트관리자").loginId("po_admin_" + suffix).password("hashed").build());
            LoginUser loginUser = new LoginUser(admin.getAdminId(), LoginUser.ROLE_ADMIN);

            FloorEntity floor1 = floorRepo.saveAndFlush(FloorEntity.builder()
                    .branch(branch1).floorName("T1" + suffix).floorOrder(10).floorType(FloorType.NORMAL).active(true).build());
            FloorEntity floor2 = floorRepo.saveAndFlush(FloorEntity.builder()
                    .branch(branch2).floorName("T2" + suffix).floorOrder(10).floorType(FloorType.NORMAL).active(true).build());
            ZoneEntity zone1 = zoneRepo.saveAndFlush(new ZoneEntity(floor1, "A", "테스트1"));
            ZoneEntity zone2 = zoneRepo.saveAndFlush(new ZoneEntity(floor2, "A", "테스트2"));

            SeatEntity seat1 = new SeatEntity(zone1, "A-01", SeatType.NORMAL);
            seat1.updateOccupancy(OccupancyStatus.EMPTY, null);
            seat1 = seatRepo.saveAndFlush(seat1);

            SeatEntity seat2 = new SeatEntity(zone1, "A-02", SeatType.NORMAL);
            seat2.updateOccupancy(OccupancyStatus.EMPTY, null);
            seat2 = seatRepo.saveAndFlush(seat2);

            SeatEntity seat3Branch2 = new SeatEntity(zone2, "A-01", SeatType.NORMAL);
            seat3Branch2.updateOccupancy(OccupancyStatus.EMPTY, null);
            seat3Branch2 = seatRepo.saveAndFlush(seat3Branch2);

            // 1) Real DB seat lookup & occupiedSeatIds (branch 1 and branch 2 by branch-1 admin)
            SeatListResponse initialSeats = persistence.getSeats(loginUser, 1L, floor1.getFloorId(), zone1.getZoneId());
            assertThat(initialSeats.seats()).hasSize(2);
            assertThat(initialSeats.occupiedSeatIds()).isEmpty();

            SeatListResponse branch2Seats = persistence.getSeats(loginUser, 2L, floor2.getFloorId(), zone2.getZoneId());
            assertThat(branch2Seats.seats()).hasSize(1);

            // 2) New vehicle save -> creates VehicleEntity(size=null, NORMAL), updates vehicle.seat_id via JPQL,
            //    creates ParkingRecordEntity(PARKED, exitTime=null), marks seat1 OCCUPIED
            LocalDateTime entryTime = LocalDateTime.of(2026, 12, 24, 14, 30, 0);
            ParkingRecordDto savedNew = persistence.saveParkingRecord(
                    1L, floor1.getFloorId(), zone1.getZoneId(), seat1.getSeatId(), newPlate, entryTime);
            assertThat(savedNew.getRecordId()).isNotNull();
            assertThat(savedNew.getStatus()).isEqualTo(RecordStatus.PARKED);
            assertThat(savedNew.getEntryTime()).isEqualTo(entryTime);
            assertThat(savedNew.getExitTime()).isNull();

            VehicleEntity reloadedNew = vehicleRepo.findById(savedNew.getVehicleId()).orElseThrow();
            assertThat(reloadedNew.getVehicleSize()).isNull();
            assertThat(reloadedNew.getVehicleType()).isEqualTo(VehicleType.NORMAL);
            assertThat(reloadedNew.getSeat().getSeatId()).isEqualTo(seat1.getSeatId());
            assertThat(seatRepo.findById(seat1.getSeatId()).orElseThrow().getOccupancyStatus())
                    .isEqualTo(OccupancyStatus.OCCUPIED);

            // 3) Occupied seat blocked (409 SEAT_OCCUPIED)
            Long seat1Id = seat1.getSeatId();
            assertThatThrownBy(() -> persistence.saveParkingRecord(
                    1L, floor1.getFloorId(), zone1.getZoneId(), seat1Id, existingPlate, entryTime))
                    .isInstanceOf(WookParkingOnlyApiException.class)
                    .extracting("code").isEqualTo("SEAT_OCCUPIED");

            // 4) Cross-branch open record blocked (newPlate is open in branch 1 -> blocked in branch 2!)
            Long seat3Id = seat3Branch2.getSeatId();
            assertThatThrownBy(() -> persistence.saveParkingRecord(
                    2L, floor2.getFloorId(), zone2.getZoneId(), seat3Id, newPlate, entryTime))
                    .isInstanceOf(WookParkingOnlyApiException.class)
                    .extracting("code").isEqualTo("VEHICLE_ALREADY_PARKED");

            // 5) Existing vehicle with stale seat_id (no open record) -> reuses vehicleId & updates seat_id!
            VehicleEntity existing = vehicleRepo.saveAndFlush(new VehicleEntity(existingPlate, "소", VehicleType.NORMAL));
            Long existingVehicleId = existing.getVehicleId();
            SeatEntity staleSeat = seat3Branch2;
            txTemplate.executeWithoutResult(status ->
                    parkingOnlyRepo.updateVehicleSeat(existingVehicleId, staleSeat, LocalDateTime.now()));
            assertThat(vehicleRepo.findById(existingVehicleId).orElseThrow().getSeat().getSeatId())
                    .isEqualTo(seat3Branch2.getSeatId());

            ParkingRecordDto savedExisting = persistence.saveParkingRecord(
                    1L, floor1.getFloorId(), zone1.getZoneId(), seat2.getSeatId(), existingPlate, entryTime);
            assertThat(savedExisting.getVehicleId()).isEqualTo(existingVehicleId);
            assertThat(vehicleRepo.findById(existingVehicleId).orElseThrow().getSeat().getSeatId())
                    .isEqualTo(seat2.getSeatId());

            // 6) Real PostgreSQL full rollback of saveParkingRecord():
            //    new VehicleEntity insert + JPQL updateVehicleSeat execute first, then NULL entry_time triggers
            //    PostgreSQL NOT NULL violation -> entire transaction rolls back cleanly!
            Long floor2Id = floor2.getFloorId();
            Long zone2Id = zone2.getZoneId();
            assertThatThrownBy(() -> persistence.saveParkingRecord(
                    2L, floor2Id, zone2Id, seat3Id, rollbackPlate, null))
                    .isInstanceOf(RuntimeException.class);

            assertThat(vehicleRepo.findByPlateIgnoreSpace(rollbackPlate)).isEmpty();
            assertThat(seatRepo.findById(seat3Branch2.getSeatId()).orElseThrow().getOccupancyStatus())
                    .isEqualTo(OccupancyStatus.EMPTY);
            assertThat(parkingOnlyRepo.existsOpenRecordBySeatId(seat3Branch2.getSeatId())).isFalse();

            // Check occupiedSeatIds and occupiedRecords reflect real DB seats 1 and 2 with actual plateNumbers
            SeatListResponse finalSeats = persistence.getSeats(loginUser, 1L, floor1.getFloorId(), zone1.getZoneId());
            assertThat(finalSeats.occupiedSeatIds()).containsExactlyInAnyOrder(seat1.getSeatId(), seat2.getSeatId());
            assertThat(finalSeats.occupiedRecords()).hasSize(2);
            assertThat(finalSeats.occupiedRecords())
                    .extracting(ParkingRecordDto::getPlateNumber)
                    .containsExactlyInAnyOrder(newPlate, existingPlate);
        }
    }
}
