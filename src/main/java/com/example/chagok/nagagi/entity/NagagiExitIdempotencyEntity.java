package com.example.chagok.nagagi.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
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
@Table(
        name = "nagagi_exit_idempotency",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_nagagi_exit_idem",
                columnNames = {"admin_id", "session_id", "detection_id", "request_id"}))
public class NagagiExitIdempotencyEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "detection_id", nullable = false, length = 80)
    private String detectionId;

    @Column(name = "request_id", nullable = false, length = 64)
    private String requestId;

    @Column(name = "record_id", nullable = false)
    private Long recordId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
