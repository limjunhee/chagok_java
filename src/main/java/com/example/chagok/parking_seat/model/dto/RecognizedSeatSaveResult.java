package com.example.chagok.parking_seat.model.dto;

import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;

import java.util.List;

/**
 * 사진에서 인식한 주차면을 일괄 등록한 뒤 리액트에 돌려주는 응답입니다.
 * 실제 DB의 층 ID와 구역 ID, 저장 결과를 보내 화면의 목록과 안내를 바로 갱신합니다.
 *
 * @param floor 이번 요청에서 조회하거나 생성한 층
 * @param zone 이번 요청에서 조회하거나 생성한 구역
 * @param seats 기존 주차면과 이번에 추가한 주차면을 합친 해당 구역의 전체 목록
 * @param savedCount 이번 요청으로 새로 추가된 주차면 수. 모두 이미 등록돼 있으면 0입니다.
 */
public record RecognizedSeatSaveResult(
        FloorDto floor,
        ZoneDto zone,
        List<SeatDto> seats,
        int savedCount
) {
}
