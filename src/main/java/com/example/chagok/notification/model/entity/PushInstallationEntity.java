package com.example.chagok.notification.model.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "push_installation", indexes = @Index(name = "idx_push_installation_member", columnList = "member_id"))
public class PushInstallationEntity {

    public enum Platform {
        ANDROID, WEB
    }

    @Id
    @Column(name = "installation_id", nullable = false)
    private UUID installationId;

    @Column(nullable = false, length = 255)
    private String fid;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Platform platform;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
