package com.example.chagok.Parking_record.model.entity;

public enum PaymentState {
    UNPAID, // 미정산 (기존 기록은 NULL → 코드에서 UNPAID로 봄)
    PAID,   // 정산 완료
    FREE    // 무료 (회차 시간 안, 회원 무료 시간 안)
}