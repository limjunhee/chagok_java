package com.example.chagok.payment.model.entity;

import com.example.chagok.BaseTime;
import com.example.chagok.branch.model.entity.BranchEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// 지점별 주차 요금 규칙 (지점마다 한 줄, 관리자가 바꿀 수 있어서 @Setter)
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
@Setter
@Table(name = "fee_policy")
public class FeePolicyEntity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE)
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "policy_id")
    private Long policyId;

    @Setter(AccessLevel.NONE)
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "branch_id", nullable = false, unique = true)
    private BranchEntity branch;

    @Column(name = "grace_free_minutes", nullable = false)
    private Integer graceFreeMinutes;   // 회차 무료: 입차 후 이 시간 안에 나가면 무료 (예: 30)

    @Column(name = "unit_minutes", nullable = false)
    private Integer unitMinutes;        // 요금 단위 시간 (예: 10분)

    @Column(name = "unit_price", nullable = false)
    private Integer unitPrice;          // 단위 시간당 요금 (예: 1000원)

    @Column(name = "daily_max", nullable = false)
    private Integer dailyMax;           // 하루 최대 요금 (예: 30000원)

    @Column(name = "exit_grace_minutes", nullable = false)
    private Integer exitGraceMinutes;   // 결제 후 출차 유예 시간 (예: 15분)

    @Column(name = "member_free_minutes", nullable = false)
    private Integer memberFreeMinutes;  // 일반 회원 무료 시간 (예: 60)

    @Column(name = "vip_free_minutes", nullable = false)
    private Integer vipFreeMinutes;     // VIP 회원 무료 시간 (예: 120)
}