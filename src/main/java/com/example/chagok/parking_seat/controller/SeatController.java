package com.example.chagok.parking_seat.controller;

import com.example.chagok.parking_seat.model.dto.RecognizedSeatSaveResult;
import com.example.chagok.parking_seat.model.dto.SeatDto;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.service.SeatService;
import com.example.chagok.config.jwt.LoginUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

// 주차면 관련 HTTP 요청을 받아 서비스에 전달합니다.
@RestController
@RequiredArgsConstructor
public class SeatController {

    private final SeatService seatService;

    // 구역에 새 주차면을 등록합니다.
    @PostMapping("/post_seats")
    public ResponseEntity<SeatDto> postSeat(@AuthenticationPrincipal LoginUser loginUser, @RequestBody CreateRequest request) {
        SeatDto seat = seatService.createSeat(loginUser, request.zoneId(), request.seatNo(), request.seatType());
        return ResponseEntity.status(HttpStatus.CREATED).body(seat);
    }

    // 해당 구역의 주차면 목록을 조회합니다.
    @GetMapping("/get_seats")
    public List<SeatDto> getSeats(@RequestParam("zoneId") Long zoneId) {
        return seatService.getSeats(zoneId);
    }

    // 주차면 저장 버튼에서 보낸 인식 번호 목록을 받아 한 구역 단위로 일괄 등록합니다.
    // 서비스가 확정한 층·구역과 저장 후 구역의 주차면 목록을 반환합니다.
    @PostMapping("/parking/seats/recognized")
    public RecognizedSeatSaveResult saveRecognizedSeats(@AuthenticationPrincipal LoginUser loginUser, @RequestBody RecognizedSeatsRequest request) {
        return seatService.saveRecognizedSeats(
                loginUser, request.branchId(), request.floorName(), request.floorOrder(), request.zoneName(), request.seatNos());
    }

    // 저장된 주차면 버튼은 지점·층 이름·구역명으로 해당 구역의 DB 목록을 조회합니다.
    // 화면이 층 ID와 구역 ID를 아직 불러오지 않았어도 선택한 위치로 조회할 수 있습니다.
    @GetMapping("/parking/seats/recognized")
    public List<SeatDto> getStoredZoneSeats(
            @RequestParam("branchId") Long branchId,
            @RequestParam("floorName") String floorName,
            @RequestParam("zoneName") String zoneName) {
        return seatService.getStoredZoneSeats(branchId, floorName, zoneName);
    }

    // 주차면 번호와 유형을 수정합니다.
    @PatchMapping("/patch_seats")
    public SeatDto patchSeat(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("seatId") Long seatId, @RequestBody UpdateRequest request) {
        return seatService.updateSeat(loginUser, seatId, request.seatNo(), request.seatType());
    }

    // 주차면 사용을 중지하거나 재개합니다.
    @PatchMapping("/active_seats")
    public SeatDto activeSeat(@AuthenticationPrincipal LoginUser loginUser, @RequestParam("seatId") Long seatId, @RequestBody ActiveRequest request) {
        return seatService.changeActive(loginUser, seatId, request.active());
    }

    // 지점에서 현재 이용 가능한 빈자리 수를 조회합니다.
    @GetMapping("/get_remainSeats")
    public RemainingSeatsResponse getRemainingSeats(@RequestParam("branchId") Long branchId) {
        return new RemainingSeatsResponse(branchId, seatService.getRemainingSeats(branchId));
    }

    // 주차면 등록 요청 데이터입니다.
    public record CreateRequest(Long zoneId, String seatNo, SeatType seatType) {
    }

    /**
     * 사진 인식이 끝난 뒤 사용자가 저장을 누르면 전달하는 요청입니다.
     *
     * @param branchId 층을 조회하거나 등록할 지점 ID
     * @param floorName 화면에서 선택한 층 이름
     * @param floorOrder 새 층을 등록할 때 적용할 정렬 순서. 예를 들어 B1은 -1입니다.
     * @param zoneName 화면에서 선택한 구역명
     * @param seatNos 해당 구역에서 인식된 주차면 번호 목록
     */
    public record RecognizedSeatsRequest(
            Long branchId, String floorName, Integer floorOrder, String zoneName, List<String> seatNos) {
    }

    // 주차면 수정 요청 데이터입니다.
    public record UpdateRequest(String seatNo, SeatType seatType) {
    }

    // 사용 여부를 true 또는 false로 전달합니다.
    public record ActiveRequest(Boolean active) {
    }

    // 지점 ID와 남은 자리 수를 반환합니다.
    public record RemainingSeatsResponse(Long branchId, long remainingSeats) {
    }
}
