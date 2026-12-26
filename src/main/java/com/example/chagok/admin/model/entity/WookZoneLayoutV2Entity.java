package com.example.chagok.admin.model.entity;

import com.example.chagok.BaseTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "wook_zone_layout_v2")
public class WookZoneLayoutV2Entity extends BaseTime {

    @Id
    @Column(name = "zone_id")
    private Long zoneId;

    @Column(name = "reference_width", nullable = false)
    private Integer referenceWidth;

    @Column(name = "reference_height", nullable = false)
    private Integer referenceHeight;

    @Column(name = "seats_json", nullable = false, columnDefinition = "TEXT")
    private String seatsJson;

    @Builder.Default
    @Column(name = "revision", nullable = false, columnDefinition = "bigint default 1")
    private long revision = 1L;
}
