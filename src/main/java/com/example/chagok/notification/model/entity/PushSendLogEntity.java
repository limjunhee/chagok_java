package com.example.chagok.notification.model.entity;

import java.time.LocalDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 공지 발송(NOTICE)과 나가기 정산 안내(NAGAGI_PAYMENT_REQUEST)가 공용으로 사용하는 단일 FCM 발송 로그 테이블.
 * push_installation과 연결되며(DB FK ON DELETE SET NULL), FID 등 민감 정보는 저장하지 않는다.
 */
@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(
        name = "push_send_log",
        indexes = {
                @Index(name = "idx_push_send_log_batch", columnList = "batch_id"),
                @Index(name = "idx_push_send_log_record_type", columnList = "record_id, message_type")
        })
public class PushSendLogEntity {

    public static final String TYPE_NOTICE = "NOTICE";
    public static final String TYPE_NAGAGI_PAYMENT_REQUEST = "NAGAGI_PAYMENT_REQUEST";

    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_UNKNOWN = "UNKNOWN";
    public static final String STATUS_NO_MEMBER = "NO_MEMBER";
    public static final String STATUS_NO_DEVICE = "NO_DEVICE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "log_id")
    private Long logId;

    @Column(name = "batch_id", nullable = false, length = 36)
    private String batchId;

    @Column(name = "message_type", nullable = false, length = 40)
    private String messageType;

    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "installation_id")
    private UUID installationId;

    @Column(name = "platform", length = 16)
    private String platform;

    @Column(name = "record_id")
    private Long recordId;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "body", nullable = false, length = 500)
    private String body;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "error_code", length = 80)
    private String errorCode;

    @Column(name = "error_message", length = 300)
    private String errorMessage;

    @Column(name = "sent_at", nullable = false)
    private LocalDateTime sentAt;
}
