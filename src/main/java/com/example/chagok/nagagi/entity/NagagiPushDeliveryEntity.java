package com.example.chagok.nagagi.entity;

import java.time.LocalDateTime;
import java.util.UUID;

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
import lombok.Setter;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(
        name = "nagagi_push_delivery",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_nagagi_push_delivery_req_install",
                columnNames = {"push_request_id", "installation_id"}))
public class NagagiPushDeliveryEntity {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_DISPATCHING = "DISPATCHING";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "delivery_id")
    private Long deliveryId;

    @Column(name = "push_request_id", nullable = false)
    private Long pushRequestId;

    @Column(name = "installation_id", nullable = false)
    private UUID installationId;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "platform", nullable = false, length = 16)
    private String platform;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "error_code", length = 80)
    private String errorCode;

    @Column(name = "error_message", length = 300)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
