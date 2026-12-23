package com.example.chagok.parking_floor.model.entity;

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
@NoArgsConstructor(access = AccessLevel.PROTECTED) // 외부에서 빈 객체를 만들지 못하도록 방지
@AllArgsConstructor(access = AccessLevel.PRIVATE) // 외부에서 이 클래스의 전체 필드 생성자를 직접 만드는 것만 방지(빌더 엔티티를 만드는 건 가능)
@Table(name = "parking_floor", uniqueConstraints = @UniqueConstraint(name = "uk_floor_branch_name", columnNames = {
        "branch_id", "floor_name" }))
@Builder
@Setter 
public class FloorEntity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE) // setter로 PK 바뀌는거 방지
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "floor_id")
    private Long floorId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "branch_id", nullable = false)
    private BranchEntity branch;

    @Column(name = "floor_name", nullable = false, length = 10)
    private String floorName;

    @Column(name = "floor_order", nullable = false)
    private Integer floorOrder; // B2 = -2, B1 = -1, 1F = 1

    @Enumerated(EnumType.STRING)
    @Column(name = "floor_type", nullable = false, length = 20)
    private FloorType floorType;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    @Column(name = "description", length = 100)
    private String description;
}