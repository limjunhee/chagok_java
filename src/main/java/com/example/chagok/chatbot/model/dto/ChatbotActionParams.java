package com.example.chagok.chatbot.model.dto;

import com.example.chagok.member.model.entity.MemberGrade;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalTime;
import java.util.List;

// 관리자 챗봇이 제안한 변경 작업(확인 카드)의 실행 값
// Python이 실제 조회로 찾은 ID와 변경 전 값을 담아 보내고, Spring은 실행 직전에 다시 검증합니다.
public final class ChatbotActionParams {

    private ChatbotActionParams() {
    }

    // [CREATE] 주차 구역 생성 (+ 이미지에서 인식한 주차면 번호)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreateZone(Long floorId, String floorName, String zoneName, String description,
            List<String> seatNos) {
    }

    // [UPDATE] 회원 등급 변경
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MemberGradeChange(Long memberId, String loginId, MemberGrade beforeGrade, MemberGrade afterGrade) {
    }

    // [UPDATE] 지점 운영 시간 변경 (보내지 않은 값은 유지)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BranchHours(Long branchId, LocalTime beforeOpenTime, LocalTime beforeCloseTime,
            LocalTime openTime, LocalTime closeTime) {
    }

    // [UPDATE] 주차 구역 비활성화
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ZoneDeactivate(Long zoneId, String floorName, String zoneName) {
    }

    // [DELETE] 회원-차량 등록 해제
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RegisterDelete(Long registerId, Long vehicleId, Long memberId, String plateNumber) {
    }
}
