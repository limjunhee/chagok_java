package com.example.chagok.payment.model.entity;

public enum PaymentStatus {
    READY,       // 결제 준비 (주문번호 발급, 금액 고정)
    PROCESSING,  // 토스에 승인 요청 중 (이 상태로 바꾼 요청 하나만 승인 진행)
    DONE,        // 결제 완료
    FAILED,      // 결제창 실패·취소 또는 승인 실패
    CANCELED     // 결제 후 취소(환불)
}