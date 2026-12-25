package com.example.chagok.Parking_record.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.Parking_record.model.entity.*;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_seat.model.entity.*;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.payment.service.PaymentService;
import com.example.chagok.register.repository.RegisterRepository;
import com.example.chagok.vehicle.model.entity.*;
import com.example.chagok.vehicle.repository.VehicleRepository;

class ParkingRecordConsistencyTest {
    final ParkingRecordRepository records = mock(ParkingRecordRepository.class);
    final BranchRepository branches = mock(BranchRepository.class);
    final SeatRepository seats = mock(SeatRepository.class);
    final VehicleRepository vehicles = mock(VehicleRepository.class);
    final NotificationService notifications = mock(NotificationService.class);
    final ParkingRecordService service = new ParkingRecordService(records, branches, seats, vehicles,
            mock(AccessChecker.class), mock(RegisterRepository.class), notifications, mock(PaymentService.class));
    final LoginUser admin = new LoginUser(1L, LoginUser.ROLE_ADMIN);
    final BranchEntity branch = BranchEntity.builder().branchId(1L).build();
    final VehicleEntity car = new VehicleEntity("12가3456", null, VehicleType.NORMAL);
    SeatEntity first;
    SeatEntity second;

    @BeforeEach
    void setup() {
        var floor = FloorEntity.builder().branch(branch).active(true).build();
        var zone = new ZoneEntity(floor, "B", "");
        first = new SeatEntity(zone, "B-01", SeatType.NORMAL);
        second = new SeatEntity(zone, "B-02", SeatType.NORMAL);
        ReflectionTestUtils.setField(first, "seatId", 101L);
        ReflectionTestUtils.setField(second, "seatId", 102L);
        ReflectionTestUtils.setField(car, "vehicleId", 1L);
        for (SeatEntity seat : List.of(first, second)) {
            seat.updateOccupancy(OccupancyStatus.EMPTY, LocalDateTime.now());
            when(seats.findById(seat.getSeatId())).thenReturn(Optional.of(seat));
            when(seats.findByIdForUpdate(seat.getSeatId())).thenReturn(Optional.of(seat));
        }
        when(branches.findById(1L)).thenReturn(Optional.of(branch));
        when(vehicles.findByIdForUpdate(1L)).thenReturn(Optional.of(car));
        when(vehicles.findByPlateIgnoreSpaceForUpdate(anyString())).thenReturn(Optional.of(car));
        when(records.saveAndFlush(any())).thenAnswer(inv -> {
            ParkingRecordEntity record = inv.getArgument(0);
            ReflectionTestUtils.setField(record, "recordId", 11L);
            when(records.findById(11L)).thenReturn(Optional.of(record));
            return record;
        });
    }

    @Test
    void createMoveAndExitKeepVehicleRecordAndOccupancyTogetherAndPreserveHistory() {
        var created = service.createRecord(ParkingRecordDto.builder().branchId(1L).vehicleId(1L).seatId(101L).build());
        assertThat(created.getSeatId()).isEqualTo(101L);
        assertThat(car.getSeat()).isSameAs(first);
        assertThat(first.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);

        service.updateStatus(admin, 11L, ParkingRecordDto.builder().status(RecordStatus.PARKED).seatId(102L).build());
        assertThat(car.getSeat()).isSameAs(second);
        assertThat(records.findById(11L).orElseThrow().getSeat()).isSameAs(second);
        assertThat(first.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(second.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);

        var exited = service.updateStatus(admin, 11L, ParkingRecordDto.builder().status(RecordStatus.EXITED).build());
        assertThat(car.getSeat()).isNull();
        assertThat(second.getOccupancyStatus()).isEqualTo(OccupancyStatus.EMPTY);
        assertThat(exited.getSeatId()).isEqualTo(102L);
        assertThat(exited.getExitTime()).isNotNull();
        assertThatThrownBy(() -> service.updateStatus(admin, 11L,
                ParkingRecordDto.builder().status(RecordStatus.PARKED).build())).isInstanceOf(ResponseStatusException.class);
        verify(notifications, times(3)).signalBranchAdmins(1L, NotificationService.PARKING_CHANGED);
    }

    @Test
    void anotherLinkedVehiclePreventsOverwritingAnApparentlyEmptySeat() {
        when(vehicles.existsBySeat_SeatIdAndVehicleIdNot(101L, 1L)).thenReturn(true);
        assertThatThrownBy(() -> service.createRecord(ParkingRecordDto.builder()
                .branchId(1L).vehicleId(1L).seatId(101L).build())).isInstanceOf(ResponseStatusException.class);
        assertThat(car.getSeat()).isNull();
        verify(records, never()).saveAndFlush(any());
    }

    @Test
    void releasingHistoricalSeatDoesNotClearNewLocationOrAnotherOccupantsState() {
        car.changeParkingSeat(second);
        first.updateOccupancy(OccupancyStatus.OCCUPIED, LocalDateTime.now());
        ParkingStateTransitions.release(car, first, LocalDateTime.now(), true);
        assertThat(car.getSeat()).isSameAs(second);
        assertThat(first.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
    }

    @Test
    void finalExitOfExitingRecordPreservesHistoricalSeatAndDoesNotAlterNewOccupant() {
        LocalDateTime otherDetectedAt = LocalDateTime.of(2026, 12, 25, 22, 0);
        first.updateOccupancy(OccupancyStatus.OCCUPIED, otherDetectedAt);
        ParkingRecordEntity exitingRecord = ParkingRecordEntity.builder()
                .recordId(21L)
                .branch(branch)
                .seat(first) // historical seat
                .vehicle(car)
                .entryTime(LocalDateTime.of(2026, 12, 25, 20, 0))
                .exitTime(null)
                .status(RecordStatus.EXITING)
                .build();
        car.changeParkingSeat(null); // already departed seat
        when(records.findById(21L)).thenReturn(Optional.of(exitingRecord));
        doReturn(exitingRecord).when(records).saveAndFlush(exitingRecord);

        var exited = service.updateStatus(admin, 21L, ParkingRecordDto.builder().status(RecordStatus.EXITED).build());
        assertThat(exited.getStatus()).isEqualTo(RecordStatus.EXITED);
        assertThat(exited.getExitTime()).isNotNull();
        assertThat(exited.getSeatId()).isEqualTo(101L); // historical seat preserved
        assertThat(car.getSeat()).isNull();
        // Historical seat already occupied by another car MUST NOT be cleared or overwritten
        assertThat(first.getOccupancyStatus()).isEqualTo(OccupancyStatus.OCCUPIED);
        assertThat(first.getLastDetectedAt()).isEqualTo(otherDetectedAt);
    }
}
