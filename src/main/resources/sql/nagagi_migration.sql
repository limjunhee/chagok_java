-- 관리자 "나가기" 전용 테이블 생성 마이그레이션 (PostgreSQL)
-- 기존 테이블 및 데이터는 일절 변경하지 않으며 멱등 실행 가능합니다.

BEGIN;

CREATE TABLE IF NOT EXISTS nagagi_session (
    session_id VARCHAR(36) PRIMARY KEY,
    admin_id BIGINT NOT NULL,
    branch_id BIGINT NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    analysis_status VARCHAR(20) NOT NULL
        CHECK (analysis_status IN ('ACCEPTED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELED', 'EXPIRED')),
    progress INTEGER NOT NULL DEFAULT 0,
    last_seq BIGINT NOT NULL DEFAULT 0,
    media_path VARCHAR(500),
    media_content_type VARCHAR(100),
    media_size_bytes BIGINT,
    media_expires_at TIMESTAMP(6) WITHOUT TIME ZONE,
    error_code VARCHAR(80),
    error_message VARCHAR(500),
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    finished_at TIMESTAMP(6) WITHOUT TIME ZONE,
    CONSTRAINT uk_nagagi_session_owner_request UNIQUE (admin_id, branch_id, request_id)
);

CREATE INDEX IF NOT EXISTS idx_nagagi_session_owner_created
    ON nagagi_session (admin_id, branch_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_nagagi_session_media_expires
    ON nagagi_session (media_expires_at)
    WHERE media_path IS NOT NULL;

CREATE TABLE IF NOT EXISTS nagagi_fee_snapshot (
    snapshot_id BIGSERIAL PRIMARY KEY,
    record_id BIGINT NOT NULL,
    branch_id BIGINT NOT NULL,
    vehicle_id BIGINT NOT NULL,
    member_id BIGINT,
    plate_number VARCHAR(32) NOT NULL,
    recognized_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    entry_time TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    calculated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    parked_minutes BIGINT NOT NULL,
    free_minutes BIGINT NOT NULL,
    charged_minutes BIGINT NOT NULL,
    total_fee INTEGER NOT NULL,
    initial_paid_amount INTEGER NOT NULL,
    initial_amount_due INTEGER NOT NULL,
    first_session_id VARCHAR(36) NOT NULL,
    first_detection_id VARCHAR(80) NOT NULL,
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT uk_nagagi_fee_snapshot_record UNIQUE (record_id)
);

CREATE TABLE IF NOT EXISTS nagagi_detection (
    id BIGSERIAL PRIMARY KEY,
    session_id VARCHAR(36) NOT NULL REFERENCES nagagi_session(session_id) ON DELETE CASCADE,
    detection_id VARCHAR(80) NOT NULL,
    source_seq BIGINT NOT NULL,
    plate_number VARCHAR(32),
    recognition_status VARCHAR(20) NOT NULL
        CHECK (recognition_status IN ('CONFIRMED', 'UNREADABLE')),
    video_time_ms BIGINT,
    confidence DOUBLE PRECISION,
    recognized_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    vehicle_id BIGINT,
    member_id BIGINT,
    record_id BIGINT,
    snapshot_id BIGINT REFERENCES nagagi_fee_snapshot(snapshot_id),
    match_error_reason VARCHAR(300),
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT uk_nagagi_detection_session_det UNIQUE (session_id, detection_id),
    CONSTRAINT uk_nagagi_detection_session_seq UNIQUE (session_id, source_seq)
);

CREATE INDEX IF NOT EXISTS idx_nagagi_detection_session_id
    ON nagagi_detection (session_id, id ASC);

CREATE INDEX IF NOT EXISTS idx_nagagi_detection_record_id
    ON nagagi_detection (record_id);

CREATE TABLE IF NOT EXISTS nagagi_push_request (
    push_request_id BIGSERIAL PRIMARY KEY,
    record_id BIGINT NOT NULL,
    snapshot_id BIGINT NOT NULL REFERENCES nagagi_fee_snapshot(snapshot_id),
    member_id BIGINT,
    amount_due_at_request INTEGER NOT NULL,
    status VARCHAR(20) NOT NULL
        CHECK (status IN ('NOT_REQUIRED', 'NO_MEMBER', 'NO_DEVICE', 'PENDING', 'ACCEPTED', 'FAILED', 'UNKNOWN')),
    total_devices INTEGER NOT NULL DEFAULT 0,
    accepted_devices INTEGER NOT NULL DEFAULT 0,
    failed_devices INTEGER NOT NULL DEFAULT 0,
    unknown_devices INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    completed_at TIMESTAMP(6) WITHOUT TIME ZONE,
    CONSTRAINT uk_nagagi_push_request_record_snapshot UNIQUE (record_id, snapshot_id)
);

CREATE INDEX IF NOT EXISTS idx_nagagi_push_request_record
    ON nagagi_push_request (record_id, push_request_id DESC);

CREATE TABLE IF NOT EXISTS nagagi_push_delivery (
    delivery_id BIGSERIAL PRIMARY KEY,
    push_request_id BIGINT NOT NULL REFERENCES nagagi_push_request(push_request_id) ON DELETE CASCADE,
    installation_id UUID NOT NULL,
    member_id BIGINT NOT NULL,
    platform VARCHAR(16) NOT NULL,
    status VARCHAR(20) NOT NULL
        CHECK (status IN ('PENDING', 'DISPATCHING', 'ACCEPTED', 'FAILED', 'UNKNOWN')),
    error_code VARCHAR(80),
    error_message VARCHAR(300),
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT uk_nagagi_push_delivery_req_install UNIQUE (push_request_id, installation_id)
);

CREATE INDEX IF NOT EXISTS idx_nagagi_push_delivery_req
    ON nagagi_push_delivery (push_request_id, delivery_id ASC);

CREATE TABLE IF NOT EXISTS nagagi_exit_idempotency (
    id BIGSERIAL PRIMARY KEY,
    admin_id BIGINT NOT NULL,
    session_id VARCHAR(36) NOT NULL,
    detection_id VARCHAR(80) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    record_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT uk_nagagi_exit_idem UNIQUE (admin_id, session_id, detection_id, request_id)
);

COMMIT;
