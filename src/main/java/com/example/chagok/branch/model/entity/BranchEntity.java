package com.example.chagok.branch.model.entity;

import lombok.*;
import java.time.LocalTime;
import com.example.chagok.BaseTime;
import jakarta.persistence.*;

@Builder
@Entity
@Getter
@ToString 
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // 외부에서 빈 객체를 만들지 못하도록 방지
@AllArgsConstructor(access = AccessLevel.PRIVATE) // 외부에서 이 클래스의 전체 필드 생성자를 직접 만드는 것만 방지(빌더 엔티티를 만드는 건 가능)
@Table(name = "branch")
public class BranchEntity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE) // setter로 PK 바뀌는거 방지
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "branch_id")
    private Long branchId;

    @Column(name = "branch_code", nullable = false, unique = true, length = 20)
    private String branchCode;

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    @Column(name = "address", length = 255)
    private String address;

    @Column(name = "open_time", nullable = false)
    private LocalTime openTime;

    @Column(name = "close_time", nullable = false)
    private LocalTime closeTime;

    // BranchStatus.java 에서 설정된 구조체를 따름 (OPERATING/PAUSED/CLOSED)
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private BranchStatus status;

}