package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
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
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.CreateFloorRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.CreateZoneRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.DetectedSeatItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ForceExitRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ForceExitResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ImageSize;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ParkingHistoryPageResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.SeatMappingInput;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookSeatPhotoAnalysisEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.admin.repository.WookParkingAuditRepository;
import com.example.chagok.admin.repository.WookSeatPhotoAnalysisRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookSeatPhotoReplacementService.StoredAnalysisPayload;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_seat.service.SeatService;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

import tools.jackson.databind.json.JsonMapper;

/**
 * 격리된 PostgreSQL 테스트 DB(WOOK_PARKING_ONLY_TEST_DB_URL)에서
 * 마이그레이션 SQL, 층/구역 생성, 배치 교체(제외 면 FK 보존 + get_seats 제외),
 * 강제 출차, 주차 기록 로그 조회(한국 날짜 경계·위치 없는 기록·제외된 면·count 일치)를 검증합니다.
 */
@EnabledIfEnvironmentVariable(named = "WOOK_PARKING_ONLY_TEST_DB_URL", matches = ".+")
class WookAdminFeaturesRealDbVerificationTest {

    @Test
    void verifiesMigrationFloorZoneLayoutReplacementForceExitAndHistoryFiltersOnRealPostgreSql() throws Exception {
        String testDbUrl = System.getenv("WOOK_PARKING_ONLY_TEST_DB_URL");
        assertThat(testDbUrl).doesNotEndWith("/chagok");

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + testDbUrl,
                "--app.plate-api.base-url=http://127.0.0.1:1",
                "--app.toss.mock=true",
                "--app.push.firebase.project-id=",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")) {

            // Apply migration SQL explicitly (idempotent check!)
            DataSource dataSource = ctx.getBean(DataSource.class);
            String migrationSql = new ClassPathResource("sql/wook_admin_features_migration.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute(migrationSql);
                st.execute(migrationSql); // idempotent re-run!
            }

            BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
            AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
            ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
            SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
            SeatService seatService = ctx.getBean(SeatService.class);
            VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
            ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);
            WookSeatPhotoAnalysisRepository analysisRepo = ctx.getBean(WookSeatPhotoAnalysisRepository.class);
            WookZoneLayoutV2Repository layoutRepo = ctx.getBean(WookZoneLayoutV2Repository.class);
            WookParkingAuditRepository auditRepo = ctx.getBean(WookParkingAuditRepository.class);
            WookParkingFloorService floorService = ctx.getBean(WookParkingFloorService.class);
            WookSeatPhotoReplacementService replacementService = ctx.getBean(WookSeatPhotoReplacementService.class);
            WookForceExitService forceExitService = ctx.getBean(WookForceExitService.class);
            WookParkingHistoryService historyService = ctx.getBean(WookParkingHistoryService.class);
            JsonMapper jsonMapper = ctx.getBean(JsonMapper.class);

            String sfx = UUID.randomUUID().toString().substring(0, 4);
            BranchEntity branch = branchRepo.saveAndFlush(BranchEntity.builder()
                    .branchCode("ADM" + sfx).name("테스트강남")
                    .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0))
                    .status(BranchStatus.OPERATING).build());
            AdminEntity admin = adminRepo.saveAndFlush(AdminEntity.builder()
                    .branch(branch).name("운영자").loginId("wook_adm_" + sfx).password("x").build());
            LoginUser adminUser = new LoginUser(admin.getAdminId(), LoginUser.ROLE_ADMIN);

            // 1) Create B6 floor + zone on empty floor
            FloorDto b6 = floorService.createFloor(adminUser, new CreateFloorRequest(
                    UUID.randomUUID().toString(), "B6", -6, FloorType.NORMAL, "지하 6층"));
            assertThat(b6.getFloorOrder()).isEqualTo(-6);

            ZoneDto zoneDto = floorService.createZone(adminUser, b6.getFloorId(), new CreateZoneRequest(
                    UUID.randomUUID().toString(), "A", "A구역"));
            ZoneEntity zone = zoneRepo.findById(zoneDto.getZoneId()).orElseThrow();

            SeatEntity seat1 = new SeatEntity(zone, "A-01", SeatType.NORMAL);
            seat1.updateOccupancy(OccupancyStatus.EMPTY, null);
            seat1 = seatRepo.saveAndFlush(seat1);

            SeatEntity seat2 = new SeatEntity(zone, "A-02", SeatType.NORMAL);
            seat2.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.of(2026, 12, 20, 10, 0));
            seat2 = seatRepo.saveAndFlush(seat2);

            // 2) Vehicle parked on seat2 (entered 4 days earlier on 12/20, forced exit on 12/24!)
            VehicleEntity car1 = vehicleRepo.saveAndFlush(new VehicleEntity("11가" + sfx, null, VehicleType.NORMAL));
            ParkingRecordEntity openOnSeat2 = recordRepo.saveAndFlush(ParkingRecordEntity.builder()
                    .branch(branch).seat(seat2).vehicle(car1)
                    .entryTime(LocalDateTime.of(2026, 12, 20, 10, 0))
                    .exitTime(null).status(RecordStatus.PARKED).build());

            // Vehicle with NO seat (ENTERED)
            VehicleEntity car2 = vehicleRepo.saveAndFlush(new VehicleEntity("22나" + sfx, null, VehicleType.EV));
            recordRepo.saveAndFlush(ParkingRecordEntity.builder()
                    .branch(branch).seat(null).vehicle(car2)
                    .entryTime(LocalDateTime.of(2026, 12, 24, 11, 0))
                    .exitTime(null).status(RecordStatus.ENTERED).build());

            // 3) Force exit on seat2 -> status EXITED, audit saved, seat2 EMPTY
            ForceExitResponse exitResp = forceExitService.forceExit(adminUser, seat2.getSeatId(),
                    new ForceExitRequest(UUID.randomUUID().toString(), openOnSeat2.getRecordId(), "현장 확인 완료"));
            assertThat(exitResp.status()).isEqualTo("EXITED");
            assertThat(exitResp.seatOccupancyStatus()).isEqualTo("EMPTY");
            assertThat(auditRepo.findAllByEventTypeAndRecordIdInOrderByProcessedAtDescAuditIdDesc(
                    "ADMIN_FORCE_EXIT", List.of(openOnSeat2.getRecordId()))).hasSize(1);

            // 4) Replace layout: retain seat1, retire seat2 (now empty!), add A-03
            String analysisId = UUID.randomUUID().toString();
            StoredAnalysisPayload payload = new StoredAnalysisPayload(
                    new ImageSize(1000, 500),
                    List.of(
                            new DetectedSeatItem("d-1", "A-01", "left",
                                    List.of(List.of(10.0, 10.0), List.of(100.0, 10.0), List.of(100.0, 100.0)), "UNKNOWN"),
                            new DetectedSeatItem("d-2", "A-03", "right",
                                    List.of(List.of(200.0, 10.0), List.of(300.0, 10.0), List.of(300.0, 100.0)), "UNKNOWN")),
                    true);
            LocalDateTime now = LocalDateTime.now();
            analysisRepo.saveAndFlush(WookSeatPhotoAnalysisEntity.builder()
                    .analysisId(analysisId).zoneId(zone.getZoneId()).branchId(branch.getBranchId())
                    .adminId(admin.getAdminId()).requestId(UUID.randomUUID().toString()).requestHash("h")
                    .baseRevision(0L).latest(true).status("READY").imageWidth(1000).imageHeight(500)
                    .resultJson(jsonMapper.writeValueAsString(payload))
                    .expiresAt(now.plusMinutes(30)).createdAt(now).updatedAt(now).build());

            ReplaceLayoutResponse replaced = replacementService.replaceZoneLayout(adminUser, zone.getZoneId(),
                    new ReplaceLayoutRequest(UUID.randomUUID().toString(), analysisId, 0L, List.of(
                            new SeatMappingInput("d-1", seat1.getSeatId()),
                            new SeatMappingInput("d-2", null))));
            assertThat(replaced.revision()).isEqualTo(1L);
            assertThat(replaced.retiredCount()).isEqualTo(1);
            assertThat(replaced.addedCount()).isEqualTo(1);

            // Existing get_seats MUST exclude retired seat2, while historical record still keeps FK to seat2!
            assertThat(seatService.getSeats(zone.getZoneId())).extracting("seatNo")
                    .containsExactlyInAnyOrder("A-01", "A-03");
            assertThat(layoutRepo.findById(zone.getZoneId()).orElseThrow().getRevision()).isEqualTo(1L);
            assertThat(recordRepo.findById(openOnSeat2.getRecordId()).orElseThrow().getSeat().getSeatId())
                    .isEqualTo(seat2.getSeatId());

            // 5) History query: Korean date boundary includes car1 (entered 12/20, exited today!) AND car2 (null location!)
            LocalDate today = LocalDate.now();
            ParkingHistoryPageResponse history = historyService.getHistory(
                    adminUser, today, today, null, null, null, null, false, 0, 20);
            assertThat(history.totalElements()).isGreaterThanOrEqualTo(1);

            ParkingHistoryPageResponse forcedOnly = historyService.getHistory(
                    adminUser, today.minusDays(1), today.plusDays(1), null, b6.getFloorId(), zone.getZoneId(),
                    RecordStatus.EXITED, true, 0, 20);
            assertThat(forcedOnly.totalElements()).isEqualTo(1);
            assertThat(forcedOnly.items()).hasSize(1);
            assertThat(forcedOnly.items().get(0).exitType()).isEqualTo("ADMIN_FORCE_EXIT");
            assertThat(forcedOnly.items().get(0).seatNo()).isEqualTo("A-02"); // preserved from audit/retired seat!
            assertThat(forcedOnly.items().get(0).forcedExitReason()).isEqualTo("현장 확인 완료");

            // Check null-location record (car2 ENTERED on 2026-12-24) is preserved with null floor/zone/seat!
            ParkingHistoryPageResponse nullLocHistory = historyService.getHistory(
                    adminUser, LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 24),
                    car2.getPlateNumber(), null, null, RecordStatus.ENTERED, false, 0, 20);
            assertThat(nullLocHistory.totalElements()).isEqualTo(1);
            assertThat(nullLocHistory.items().get(0).floorName()).isNull();
            assertThat(nullLocHistory.items().get(0).seatNo()).isNull();
            assertThat(nullLocHistory.items().get(0).exitType()).isNull();

            // Invalid date range -> 400
            assertThatThrownBy(() -> historyService.getHistory(
                    adminUser, LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 24),
                    null, null, null, null, false, 0, 20))
                    .isInstanceOf(WookAdminApiException.class);

            // 6) Regression test for wook_zone_layout_revision_fix.sql on a pre-existing layout row:
            //    Drop revision column in isolated test DB -> run fix SQL -> existing row gets revision=1,
            //    then bump revision=3 and re-run fix SQL -> revision=3 and existing columns are preserved!
            String revisionFixSql = new ClassPathResource("sql/wook_zone_layout_revision_fix.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            var beforeFix = layoutRepo.findById(zone.getZoneId()).orElseThrow();
            String beforeSeatsJson = beforeFix.getSeatsJson();
            int beforeWidth = beforeFix.getReferenceWidth();
            int beforeHeight = beforeFix.getReferenceHeight();

            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("ALTER TABLE public.wook_zone_layout_v2 DROP COLUMN revision;");
                st.execute(revisionFixSql);
            }
            var afterFirstFix = layoutRepo.findById(zone.getZoneId()).orElseThrow();
            assertThat(afterFirstFix.getRevision()).isEqualTo(1L);
            assertThat(afterFirstFix.getReferenceWidth()).isEqualTo(beforeWidth);
            assertThat(afterFirstFix.getReferenceHeight()).isEqualTo(beforeHeight);
            assertThat(afterFirstFix.getSeatsJson()).isEqualTo(beforeSeatsJson);

            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("UPDATE public.wook_zone_layout_v2 SET revision = 3 WHERE zone_id = " + zone.getZoneId() + ";");
                st.execute(revisionFixSql); // Re-run must NOT overwrite revision=3 back to 1!
            }
            var afterSecondFix = layoutRepo.findById(zone.getZoneId()).orElseThrow();
            assertThat(afterSecondFix.getRevision()).isEqualTo(3L);
            assertThat(afterSecondFix.getSeatsJson()).isEqualTo(beforeSeatsJson);
        }
    }
}
