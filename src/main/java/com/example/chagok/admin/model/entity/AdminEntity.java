package com.example.chagok.admin.model.entity;

import org.hibernate.annotations.ColumnDefault;

import com.example.chagok.BaseTime;
import com.example.chagok.branch.model.entity.BranchEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // 외부에서 빈 객체를 만들지 못하도록 방지
@AllArgsConstructor(access = AccessLevel.PRIVATE) // 외부에서 이 클래스의 전체 필드 생성자를 직접 만드는 것만 방지(빌더 엔티티를 만드는 건 가능)
@Table(name = "admin")
@Builder
public class AdminEntity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE) // setter로 PK 바뀌는거 방지
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "admin_id")
    private Long adminId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "branch_id", nullable = false)
    private BranchEntity branch; // 담당 지점

    @Column(name = "name", nullable = false, length = 20)
    private String name;

    @Column(name = "login_id", nullable = false, unique = true, length = 50)
    private String loginId;

    @Column(name = "password", nullable = false, length = 255)
    private String password; // BCrypt로 암호화된 값

    @Column(name = "report_email", length = 100)
    private String reportEmail; // 주간 보고서를 받을 이메일 (아직 안 정했으면 null)

    @ColumnDefault("false") // 이미 있는 관리자 행에도 false 채워짐
    @Column(name = "report_mail_enabled", nullable = false)
    private boolean reportMailEnabled; // 매주 월요일 주간 보고서 자동 전송 여부
}