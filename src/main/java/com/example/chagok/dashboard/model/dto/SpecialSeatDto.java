package com.example.chagok.dashboard.model.dto;

import java.time.LocalDateTime;
import java.util.List;

import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;

// 현 지점의 전용 주차면 목록 (VIP·장애인·전기자동차)
// 등급 전용 주차면 현황 페이지에 표시하기 위함 -> 응답 전용(record)
public record SpecialSeatDto(Long branchId, String branchName, List<Seat> seats) {

    // 전용 주차면 한 칸
    // vip -> vip 주차면 혹은 VIP 전용층에 속해 있는 주차면
    // VIP 층의 EV 주차면은 VIP·EV 둘 다 해당한다.
    public record Seat(
        Long seatId,
        SeatType seatType,
        boolean vip,
        Long floorId,
        String floorName,
        boolean vipFloor,
        String zoneName,
        String seatNo,
        boolean active,
        OccupancyStatus occupancyStatus,
        LocalDateTime lastDetectedAt) {


        // 주차면 entity를 출력하기 위해 dto로 만들어서 반환하기 
        public static Seat from(SeatEntity seat) {
            // 이 주차면의 층 정보를 불러옴 : 주차면 -> 구역 -> 층 순으로 찾기
            FloorEntity floor = seat.getZone().getFloor();

            // 바로 위에서 가져온 층이 VIP층인지 검증
            boolean vipFloor = floor.getFloorType() == FloorType.VIP_ONLY;

            return new Seat(
                seat.getSeatId(), 
                seat.getSeatType(), 
                seat.getSeatType() == SeatType.VIP || vipFloor, 
                floor.getFloorId(), 
                floor.getFloorName(), 
                vipFloor, 
                seat.getZone().getZoneName(), 
                seat.getSeatNo(), 
                seat.isActive(), 
                seat.getOccupancyStatus(), 
                seat.getLastDetectedAt());
        }
    }
}
