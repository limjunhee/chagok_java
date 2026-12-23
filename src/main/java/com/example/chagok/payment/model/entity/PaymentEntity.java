package com.example.chagok.payment.model.entity;

import com.example.chagok.BaseTime;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.member.model.entity.MemberEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import org.springframework.data.annotation.CreatedDate;

import java.time.LocalDateTime;

// 결제 한 건. orderId가 요청 ID(멱등키) 역할을 합니다.
// 상태는 아래 메서드로만 바꿉니다 (@Setter 없음: 결제 금액·상태가 아무 데서나 바뀌지 않게)
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
@Table(name = "payment",
        indexes = @Index(name = "idx_payment_record", columnList = "record_id"))
public class PaymentEntity extends BaseTime {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "payment_id")
    private Long paymentId;

    @Column(name = "order_id", nullable = false, unique = true, length = 64)
    private String orderId; // 서버가 발급한 주문번호 (같은 값으로 두 번 승인 안 됨)

    @Column(name = "order_name", nullable = false, length = 100)
    private String orderName;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "record_id", nullable = false)
    private ParkingRecordEntity record; // 한 주차 기록에 실패한 결제가 여러 건 있을 수 있음

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false)
    private MemberEntity member; // 결제한 회원

    @Column(name = "amount", nullable = false)
    private Integer amount; // 서버가 계산한 금액 (승인 때 토스 금액과 비교)

    @Column(name = "paid_until", nullable = false)
    private LocalDateTime paidUntil; // 이 시각까지의 요금 (출차 유예 계산 기준)

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PaymentStatus status;

    @Column(name = "payment_key", length = 200)
    private String paymentKey; // 토스 결제키 (승인 후 저장, 취소할 때 사용)

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "fail_reason", length = 500)
    private String failReason;

    @Column(name = "cancel_requested_at")
    private LocalDateTime cancelRequestedAt; // 토스에 취소 요청 중이면 요청 시각 (DONE 상태 그대로, 돈은 아직 환불 전)

    @Column(name = "canceled_at")
    private LocalDateTime canceledAt; // 취소(환불) 시각

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    // 승인 성공
    public void markDone(String paymentKey, LocalDateTime approvedAt) {
        this.status = PaymentStatus.DONE;
        this.paymentKey = paymentKey;
        this.approvedAt = approvedAt;
        this.failReason = null;
    }

    // 결제창 실패·취소, 또는 토스 승인 실패
    public void markFailed(String reason) {
        this.status = PaymentStatus.FAILED;
        this.failReason = reason;
    }

    // 결제 후 취소(환불)
    public void markCanceled(String reason, LocalDateTime canceledAt) {
        this.status = PaymentStatus.CANCELED;
        this.failReason = reason;
        this.canceledAt = canceledAt;
        this.cancelRequestedAt = null;
    }

    public boolean isDone() {
        return status == PaymentStatus.DONE;
    }
}