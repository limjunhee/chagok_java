package com.example.chagok.register.model.entity;

import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Entity
@EntityListeners(AuditingEntityListener.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "register", uniqueConstraints = @UniqueConstraint(name = "uk_register_member_vehicle", columnNames = {
        "member_id", "vehicle_id" }))
public class RegisterEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "register_id")
    private Long registerId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "vehicle_id", nullable = false)
    private VehicleEntity vehicle;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false)
    private MemberEntity member;

    @CreatedDate
    @Column(name = "registered_at", nullable = false, updatable = false)
    private LocalDateTime registeredAt;

    // 차량 등록 승인 상태 (기존 데이터도 칸을 추가할 수 있게 DB 기본값 APPROVED)
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "varchar(20) default 'APPROVED'")
    private RegisterStatus status = RegisterStatus.APPROVED;

    @Column(name = "processed_at")
    private LocalDateTime processedAt; // 승인·반려한 시각

    @Column(name = "processed_by")
    private Long processedBy; // 처리한 관리자 ID

    @Column(name = "reject_reason", length = 200)
    private String rejectReason; // 반려 사유

    // 관리자가 직접 연결한 경우: 바로 승인 상태
    public RegisterEntity(MemberEntity member, VehicleEntity vehicle) {
        this.member = member;
        this.vehicle = vehicle;
    }

    // 회원이 직접 등록한 경우 등: 상태를 지정해서 저장 (PENDING)
    public RegisterEntity(MemberEntity member, VehicleEntity vehicle, RegisterStatus status) {
        this.member = member;
        this.vehicle = vehicle;
        this.status = status;
    }

    // 관리자 승인
    public void approve(Long adminId) {
        this.status = RegisterStatus.APPROVED;
        this.processedAt = LocalDateTime.now();
        this.processedBy = adminId;
        this.rejectReason = null;
    }

    // 관리자 반려
    public void reject(Long adminId, String reason) {
        this.status = RegisterStatus.REJECTED;
        this.processedAt = LocalDateTime.now();
        this.processedBy = adminId;
        this.rejectReason = reason;
    }
}
