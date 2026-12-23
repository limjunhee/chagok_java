package com.example.chagok.Parking_record.model.dto;

// 번호판 인식 결과를 주차 기록에 어떻게 반영했는지 (차 1대당 1개)
// result: 입차 기록 생성 / 입차 기록 생성 (확인 필요) / 이미 주차 중 / 입차 기록 없음 / 번호판 판독 불가
//         출차: 정산 완료 출차 / 무료 출차 / 미정산 출차 ○○원 / 추가 요금 ○○원 (미정산)
public record PlateSaveResult(int order, String plateNumber, String result, Long recordId) {
}