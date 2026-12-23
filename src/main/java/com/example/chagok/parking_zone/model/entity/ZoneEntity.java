package com.example.chagok.parking_zone.model.entity;

import com.example.chagok.BaseTime;
import com.example.chagok.parking_floor.model.entity.FloorEntity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "parking_zone", uniqueConstraints = @UniqueConstraint(name = "uk_parking_zone_floor_name", columnNames = {
        "floor_id", "zone_name" }))
public class ZoneEntity extends BaseTime {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "zone_id")
    private Long zoneId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "floor_id", nullable = false)
    private FloorEntity floor;

    @Column(name = "zone_name", nullable = false, length = 10)
    private String zoneName;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "description", length = 100)
    private String description;

    public ZoneEntity(FloorEntity floor, String zoneName, String description) {
        this.floor = floor;
        this.zoneName = zoneName;
        this.description = description;
    }

    public void changeName(String zoneName) {
        this.zoneName = zoneName;
    }

    public void changeActive(boolean active) {
        this.active = active;
    }

    // [수정] 구역 설명을 변경하기 위한 메서드 추가
    public void changeDescription(String description) {
        this.description = description;
    }
}