package com.example.chagok.Parking_record.model.entity;

import com.example.chagok.BaseTime;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // 외부에서 빈 객체를 만들지 못하도록 방지
@AllArgsConstructor(access = AccessLevel.PRIVATE) // 외부에서 이 클래스의 전체 필드 생성자를 직접 만드는 것만 방지(빌더 엔티티를 만드는 건 가능)
@Table(name = "parking_record")
@Builder
@Setter 
public class ParkingRecordEntity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE)// setter로 PK 바뀌는거 방지
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "record_id")
    private Long recordId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "branch_id", nullable = false)
    private BranchEntity branch;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "seat_id") // NULLABLE: 입차 직후·확인 전
    @OnDelete(action = OnDeleteAction.SET_NULL)
    private SeatEntity seat;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "vehicle_id", nullable = false)
    private VehicleEntity vehicle;

    @Column(name = "entry_time", nullable = false)
    private LocalDateTime entryTime;

    @Column(name = "exit_time")
    private LocalDateTime exitTime; // 주차 중이면 NULL

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private RecordStatus status;

    // 일반 정보 수정 시각(updated_at)과 구분한 마지막 상태 변경 시각입니다.
    // 기존 데이터는 NULL을 허용하고, 조회 시 updated_at으로 보완합니다.
    @Setter(AccessLevel.NONE)
    @Column(name = "status_changed_at")
    private LocalDateTime statusChangedAt;

    // 최종 주차 요금 (출차 때 확정, 주차 중이면 NULL)
    @Column(name = "fee_amount")
    private Integer feeAmount;

    // 정산 상태 (기존 데이터는 NULL → getPaymentState()가 UNPAID로 돌려줌)
    @Enumerated(EnumType.STRING)
    @Column(name = "payment_state", length = 20)
    private PaymentState paymentState;

    public PaymentState getPaymentState() {
        return paymentState == null ? PaymentState.UNPAID : paymentState;
    }

    public void setStatus(RecordStatus status) {
        if (this.status != status) {
            this.statusChangedAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        }
        this.status = status;
    }

    @PrePersist
    private void initializeStatusChangedAt() {
        if (statusChangedAt == null) {
            statusChangedAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        }
    }
}
