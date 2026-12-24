package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import com.example.chagok.ChagokApplication;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.dto.WookV2Dtos.OperationalSaveOutcome;
import com.example.chagok.admin.model.dto.WookV2Dtos.SessionRecordsResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookAnalysisResultV2Repository;
import com.example.chagok.admin.service.WookPersistenceV2Service.OcrErrorSaveCommand;
import com.example.chagok.admin.service.WookPersistenceV2Service.OperationalSaveCommand;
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
import com.example.chagok.vehicle.repository.VehicleRepository;

/**
 * 별도 격리 테스트 DB(WOOK_V2_TEST_DB_URL)가 준비된 환경에서만 실행한다.
 * 운영/기본 chagok DB에는 실행하지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "WOOK_V2_TEST_DB_URL", matches = ".+")
class WookV2RealDbVerificationTest {

    @Test
    void verifiesRealDbNormalAndOcrErrorSavesOccupancyMoveConflictAndDbRecordsLookup() {
        String testDbUrl = System.getenv("WOOK_V2_TEST_DB_URL");
        assertThat(testDbUrl)
                .as("운영 DB(/chagok)가 아닌 별도 테스트 DB URL이어야 합니다.")
                .doesNotEndWith("/chagok");

        String suffix = UUID.randomUUID().toString().substring(0, 6);
        String sessionId = "realdb-" + UUID.randomUUID();
        String plateA = "99테" + suffix.substring(0, 4);
        String plateB = "88테" + suffix.substring(0, 4);

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + testDbUrl,
                "--app.plate-api.base-url=http://127.0.0.1:1",
                "--app.toss.mock=true",
                "--app.push.firebase.project-id=",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")) {

            WookPersistenceV2Service persistence = ctx.getBean(WookPersistenceV2Service.class);
            BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
            AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
            FloorRepository floorRepo = ctx.getBean(FloorRepository.class);
            ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
            SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
            VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
            ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);
            WookAnalysisResultV2Repository analysisRepo = ctx.getBean(WookAnalysisResultV2Repository.class);

            BranchEntity branch = branchRepo.saveAndFlush(BranchEntity.builder()
                    .branchCode("V2T" + suffix).name("V2테스트지점")
                    .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0))
                    .status(BranchStatus.OPERATING).build());
            AdminEntity admin = adminRepo.saveAndFlush(AdminEntity.builder()
                    .branch(branch).name("V2관리자").loginId("v2admin_" + suffix).password("hashed").build());
            FloorEntity floor = floorRepo.saveAndFlush(FloorEntity.builder()
                    .branch(branch).floorName("B1").floorOrder(-1).floorType(FloorType.NORMAL).active(true).build());
            ZoneEntity zone = zoneRepo.saveAndFlush(new ZoneEntity(floor, "Z", "V2 테스트 구역"));
            SeatEntity seat1 = seatRepo.saveAndFlush(new SeatEntity(zone, "Z-01", SeatType.NORMAL));
            SeatEntity seat2 = seatRepo.saveAndFlush(new SeatEntity(zone, "Z-02", SeatType.NORMAL));

            Long recordIdA = null;
            Long vehicleIdA = null;
            try {
                // 1) Normal save at seat1 -> PARKED + seat1 OCCUPIED + analysis link saved
                OperationalSaveOutcome saved1 = persistence.saveOperationalVehicleParking(new OperationalSaveCommand(
                        sessionId, admin.getAdminId(), branch.getBranchId(), zone.getZoneId(),
                        "v1", 1, "t1", plateA, seat1.getSeatId(), "Z-01", 1, 1.2));
                recordIdA = saved1.recordId();
                assertThat(saved1.saveStatus()).isEqualTo("SAVED");
                assertThat(seatRepo.findById(seat1.getSeatId()).orElseThrow().getOccupancyStatus())
                        .isEqualTo(OccupancyStatus.OCCUPIED);

                // 2) Conflict by plateB on seat1 -> 409 SEAT_CONFLICT
                assertThatThrownBy(() -> persistence.saveOperationalVehicleParking(new OperationalSaveCommand(
                        sessionId, admin.getAdminId(), branch.getBranchId(), zone.getZoneId(),
                        "v9", 9, "t9", plateB, seat1.getSeatId(), "Z-01", 1, 1.5)))
                        .isInstanceOf(WookV2ApiException.class)
                        .extracting("code").isEqualTo("SEAT_CONFLICT");

                // 3) Move plateA to seat2 -> same recordId UPDATED, seat1 EMPTY, seat2 OCCUPIED
                OperationalSaveOutcome moved = persistence.saveOperationalVehicleParking(new OperationalSaveCommand(
                        sessionId, admin.getAdminId(), branch.getBranchId(), zone.getZoneId(),
                        "v1", 1, "t1", plateA, seat2.getSeatId(), "Z-02", 2, 2.0));
                assertThat(moved.recordId()).isEqualTo(recordIdA);
                assertThat(moved.saveStatus()).isEqualTo("UPDATED");
                assertThat(seatRepo.findById(seat1.getSeatId()).orElseThrow().getOccupancyStatus())
                        .isEqualTo(OccupancyStatus.EMPTY);
                assertThat(seatRepo.findById(seat2.getSeatId()).orElseThrow().getOccupancyStatus())
                        .isEqualTo(OccupancyStatus.OCCUPIED);

                // 4) OCR_ERROR save at seat1 -> LOG_ONLY, no fake vehicle, no parking_record, seat1 stays EMPTY
                OperationalSaveOutcome ocrSaved = persistence.saveOcrErrorVehicleHistory(new OcrErrorSaveCommand(
                        sessionId, admin.getAdminId(), branch.getBranchId(), zone.getZoneId(),
                        "v2", 2, "t2", "PARKED", seat1.getSeatId(), "Z-01", 1, 2.5));
                assertThat(ocrSaved.saveStatus()).isEqualTo("LOG_ONLY");
                assertThat(ocrSaved.recordId()).isNull();
                assertThat(seatRepo.findById(seat1.getSeatId()).orElseThrow().getOccupancyStatus())
                        .isEqualTo(OccupancyStatus.EMPTY);

                // 5) Query DB records WITHOUT memory session (null owner/branch args)
                LoginUser loginUser = new LoginUser(admin.getAdminId(), LoginUser.ROLE_ADMIN);
                SessionRecordsResponse dbRecords = persistence.getSessionRecordsFromDb(loginUser, sessionId, null, null);
                assertThat(dbRecords.totalCount()).isEqualTo(2);
                assertThat(dbRecords.parkingRecordCount()).isEqualTo(1);
                assertThat(dbRecords.logOnlyCount()).isEqualTo(1);

                ParkingRecordEntity updated = recordRepo.findById(recordIdA).orElseThrow();
                vehicleIdA = updated.getVehicle().getVehicleId();
                assertThat(updated.getStatus()).isEqualTo(RecordStatus.PARKED);
                assertThat(updated.getSeat().getSeatId()).isEqualTo(seat2.getSeatId());
            } finally {
                analysisRepo.findAllBySessionIdOrderByEntryOrderAscAnalysisRecordIdAsc(sessionId)
                        .forEach(analysisRepo::delete);
                analysisRepo.flush();
                if (recordIdA != null) {
                    recordRepo.deleteById(recordIdA);
                    recordRepo.flush();
                }
                if (vehicleIdA != null) {
                    vehicleRepo.deleteById(vehicleIdA);
                    vehicleRepo.flush();
                }
                vehicleRepo.findByPlateIgnoreSpace(plateB).ifPresent(v -> {
                    vehicleRepo.delete(v);
                    vehicleRepo.flush();
                });
                seatRepo.deleteAll(List.of(seat1, seat2));
                seatRepo.flush();
                zoneRepo.delete(zone);
                zoneRepo.flush();
                floorRepo.delete(floor);
                floorRepo.flush();
                adminRepo.delete(admin);
                adminRepo.flush();
                branchRepo.delete(branch);
                branchRepo.flush();
            }
        }
    }
}
