package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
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
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberPushContextResponse;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberSearchItem;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.register.repository.RegisterRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;
import com.example.chagok.vehicle.repository.VehicleRepository;

/**
 * 격리된 PostgreSQL 테스트 DB(WOOK_PARKING_ONLY_TEST_DB_URL)에서만 실행하며,
 * web20-1234 연결 SQL의 멱등성 및 WookMemberPushTestService 실DB 쿼리를 검증합니다.
 */
@EnabledIfEnvironmentVariable(named = "WOOK_PARKING_ONLY_TEST_DB_URL", matches = ".+")
class WookMemberPushTestRealDbVerificationTest {

    @Test
    void verifiesIdempotentWeb20Vehicle1234LinkSqlAndMemberPushContextQueries() throws Exception {
        String testDbUrl = System.getenv("WOOK_PARKING_ONLY_TEST_DB_URL");
        assertThat(testDbUrl).doesNotEndWith("/chagok");

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ChagokApplication.class).run(
                "--server.port=0",
                "--spring.profiles.active=local",
                "--spring.datasource.url=" + testDbUrl,
                "--app.plate-api.base-url=http://127.0.0.1:1",
                "--app.toss.mock=true",
                "--app.push.firebase.project-id=",
                "--jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")) {

            WookMemberPushTestService service = ctx.getBean(WookMemberPushTestService.class);
            BranchRepository branchRepo = ctx.getBean(BranchRepository.class);
            AdminRepository adminRepo = ctx.getBean(AdminRepository.class);
            MemberRepository memberRepo = ctx.getBean(MemberRepository.class);
            VehicleRepository vehicleRepo = ctx.getBean(VehicleRepository.class);
            RegisterRepository registerRepo = ctx.getBean(RegisterRepository.class);
            PushInstallationRepository pushRepo = ctx.getBean(PushInstallationRepository.class);
            FloorRepository floorRepo = ctx.getBean(FloorRepository.class);
            ZoneRepository zoneRepo = ctx.getBean(ZoneRepository.class);
            SeatRepository seatRepo = ctx.getBean(SeatRepository.class);
            ParkingRecordRepository recordRepo = ctx.getBean(ParkingRecordRepository.class);
            DataSource dataSource = ctx.getBean(DataSource.class);

            BranchEntity branch = branchRepo.saveAndFlush(BranchEntity.builder()
                    .branchCode("PT001").name("강남점")
                    .openTime(LocalTime.of(9, 0)).closeTime(LocalTime.of(22, 0))
                    .status(BranchStatus.OPERATING).build());
            AdminEntity admin = adminRepo.saveAndFlush(AdminEntity.builder()
                    .branch(branch).name("관리자").loginId("pt_admin").password("hashed").build());
            LoginUser adminUser = new LoginUser(admin.getAdminId(), LoginUser.ROLE_ADMIN);

            MemberEntity web20 = memberRepo.saveAndFlush(MemberEntity.builder()
                    .loginId("web20").name("웹이십").password("hashed")
                    .grade(MemberGrade.NORMAL).status(MemberStatus.ACTIVE).build());
            MemberEntity noDeviceMember = memberRepo.saveAndFlush(MemberEntity.builder()
                    .loginId("user_zero").name("기기없음").password("hashed")
                    .grade(MemberGrade.NORMAL).status(MemberStatus.ACTIVE).build());
            memberRepo.saveAndFlush(MemberEntity.builder()
                    .loginId("user_out").name("탈퇴자").password("hashed")
                    .grade(MemberGrade.NORMAL).status(MemberStatus.WITHDRAWN).build());

            VehicleEntity car1234 = vehicleRepo.saveAndFlush(new VehicleEntity("1234", null, VehicleType.NORMAL));
            VehicleEntity otherEnding1234 = vehicleRepo.saveAndFlush(new VehicleEntity("12가1234", null, VehicleType.NORMAL));
            VehicleEntity secondCar = vehicleRepo.saveAndFlush(new VehicleEntity("88나8888", null, VehicleType.EV));

            UUID instId = UUID.randomUUID();
            pushRepo.saveAndFlush(PushInstallationEntity.builder()
                    .installationId(instId).memberId(web20.getMemberId())
                    .fid("test-fid-not-logged").platform(Platform.WEB).updatedAt(Instant.now()).build());

            // 1) Execute wook_link_web20_vehicle_1234.sql TWICE -> links EXACTLY web20 + 1234, zero duplicates!
            String sql = new ClassPathResource("sql/wook_link_web20_vehicle_1234.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute(sql);
                st.execute(sql);
            }

            List<RegisterEntity> regs = registerRepo.findAllByMember_MemberId(web20.getMemberId());
            assertThat(regs).hasSize(1);
            assertThat(regs.get(0).getVehicle().getVehicleId()).isEqualTo(car1234.getVehicleId());
            assertThat(regs.get(0).getStatus()).isEqualTo(RegisterStatus.APPROVED);
            assertThat(registerRepo.existsByMember_MemberIdAndVehicle_VehicleId(
                    web20.getMemberId(), otherEnding1234.getVehicleId())).isFalse();

            // Add second approved vehicle to test multi-vehicle + past exited vs open record
            registerRepo.saveAndFlush(new RegisterEntity(web20, secondCar, RegisterStatus.APPROVED));

            FloorEntity floor = floorRepo.saveAndFlush(FloorEntity.builder()
                    .branch(branch).floorName("B1").floorOrder(-1).floorType(FloorType.NORMAL).active(true).build());
            ZoneEntity zone = zoneRepo.saveAndFlush(new ZoneEntity(floor, "A", "A구역"));
            SeatEntity seat = new SeatEntity(zone, "A-01", SeatType.NORMAL);
            seat.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.now());
            seat = seatRepo.saveAndFlush(seat);

            // Past EXITED record on car1234 + current OPEN PARKED record on car1234
            recordRepo.saveAndFlush(ParkingRecordEntity.builder()
                    .branch(branch).seat(seat).vehicle(car1234)
                    .entryTime(LocalDateTime.of(2026, 12, 23, 10, 0))
                    .exitTime(LocalDateTime.of(2026, 12, 23, 12, 0))
                    .status(RecordStatus.EXITED).build());
            ParkingRecordEntity openRecord = recordRepo.saveAndFlush(ParkingRecordEntity.builder()
                    .branch(branch).seat(seat).vehicle(car1234)
                    .entryTime(LocalDateTime.of(2026, 12, 24, 14, 0))
                    .exitTime(null)
                    .status(RecordStatus.PARKED).build());

            // 2) Verify searchMembers excludes WITHDRAWN and includes zero-device member
            List<MemberSearchItem> allMembers = service.searchMembers(adminUser, null);
            assertThat(allMembers).extracting(MemberSearchItem::loginId)
                    .containsExactlyInAnyOrder("web20", "user_zero");
            assertThat(allMembers).filteredOn(m -> "web20".equals(m.loginId()))
                    .singleElement().extracting(MemberSearchItem::installationCount).isEqualTo(1L);
            assertThat(allMembers).filteredOn(m -> "user_zero".equals(m.loginId()))
                    .singleElement().extracting(MemberSearchItem::installationCount).isEqualTo(0L);

            // 3) Verify getMemberContext returns both approved vehicles with accurate open record & location
            MemberPushContextResponse ctxResp = service.getMemberContext(adminUser, web20.getMemberId());
            assertThat(ctxResp.installations()).hasSize(1);
            assertThat(ctxResp.installations().get(0).installationId()).isEqualTo(instId);
            assertThat(ctxResp.vehicles()).hasSize(2);
            assertThat(ctxResp.vehicles().get(0).vehicle().getPlateNumber()).isEqualTo("1234");
            assertThat(ctxResp.vehicles().get(0).record().getRecordId()).isEqualTo(openRecord.getRecordId());
            assertThat(ctxResp.vehicles().get(0).location().seatNo()).isEqualTo("A-01");
            assertThat(ctxResp.vehicles().get(1).vehicle().getPlateNumber()).isEqualTo("88나8888");
            assertThat(ctxResp.vehicles().get(1).record()).isNull();
            assertThat(ctxResp.vehicles().get(1).location()).isNull();

            // 4) Zero-device, zero-vehicle member context
            MemberPushContextResponse zeroCtx = service.getMemberContext(adminUser, noDeviceMember.getMemberId());
            assertThat(zeroCtx.installations()).isEmpty();
            assertThat(zeroCtx.vehicles()).isEmpty();
        }
    }
}
