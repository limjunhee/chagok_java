-- WookExit (분석하기 -> 출차하기: 주차면 이탈 관리) PostgreSQL migration
-- 1) parking_record.status CHECK 제약조건에 EXITING 상태 추가 (기존 데이터·제약 보존, 멱등)
-- 2) wook_exit_session: 출차 분석 세션·초기 스냅샷·진행 상태·미디어/타임라인 보관 메타데이터
-- 3) wook_exit_apply_log: 주차면 이탈 자동 반영 및 단건 되돌리기 영구 이력

BEGIN;

-- 1. parking_record.status CHECK 제약조건 갱신 (EXITING 추가)
DO $$
DECLARE
    constraint_row RECORD;
BEGIN
    FOR constraint_row IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE n.nspname = current_schema()
          AND t.relname = 'parking_record'
          AND c.contype = 'c'
          AND pg_get_constraintdef(c.oid) ~* '(^|[^a-z0-9_])status([^a-z0-9_]|$)'
    LOOP
        EXECUTE format('ALTER TABLE parking_record DROP CONSTRAINT %I', constraint_row.conname);
    END LOOP;
END $$;

ALTER TABLE parking_record
    ADD CONSTRAINT chk_parking_record_status
    CHECK (status IN ('ENTERED', 'PARKED', 'EXITING', 'EXITED', 'NEEDS_CHECK'));

-- 2. wook_exit_session
CREATE TABLE IF NOT EXISTS wook_exit_session (
    session_id VARCHAR(36) PRIMARY KEY,
    admin_id BIGINT NOT NULL,
    branch_id BIGINT NOT NULL,
    floor_id BIGINT NOT NULL,
    zone_id BIGINT NOT NULL,
    zone_name VARCHAR(10) NOT NULL,
    status VARCHAR(20) NOT NULL
        CHECK (status IN ('VALIDATING', 'ANALYZING', 'COMPLETED', 'FAILED', 'CANCELED')),
    initial_snapshot_json TEXT NOT NULL,
    vehicles_json TEXT,
    processed_frames INTEGER NOT NULL DEFAULT 0,
    total_frames INTEGER,
    processed_until_ms BIGINT,
    duration_ms BIGINT,
    last_event_seq BIGINT NOT NULL DEFAULT 0,
    error_code VARCHAR(80),
    error_message VARCHAR(500),
    media_path VARCHAR(500),
    media_content_type VARCHAR(100),
    media_size_bytes BIGINT,
    timeline_path VARCHAR(500),
    timeline_size_bytes BIGINT,
    media_expires_at TIMESTAMP(6) WITHOUT TIME ZONE,
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    finished_at TIMESTAMP(6) WITHOUT TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_wook_exit_session_owner_created
    ON wook_exit_session (admin_id, branch_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_wook_exit_session_media_expires
    ON wook_exit_session (media_expires_at)
    WHERE media_path IS NOT NULL OR timeline_path IS NOT NULL;

-- 3. wook_exit_apply_log
CREATE TABLE IF NOT EXISTS wook_exit_apply_log (
    event_id VARCHAR(36) PRIMARY KEY,
    session_id VARCHAR(36) NOT NULL,
    branch_id BIGINT NOT NULL,
    floor_id BIGINT NOT NULL,
    zone_id BIGINT NOT NULL,
    analysis_vehicle_id VARCHAR(64),
    track_id VARCHAR(64),
    source_seq BIGINT NOT NULL,
    source_event_key VARCHAR(160) NOT NULL,
    parking_record_id BIGINT,
    vehicle_id BIGINT,
    plate_number VARCHAR(20),
    seat_id BIGINT,
    seat_no VARCHAR(10),
    detected_video_time_ms BIGINT,
    confidence_json TEXT,
    version INTEGER NOT NULL DEFAULT 1,
    apply_status VARCHAR(20) NOT NULL
        CHECK (apply_status IN ('APPLIED', 'UNDONE', 'FAILED')),
    before_record_status VARCHAR(20),
    after_record_status VARCHAR(20),
    before_seat_occupancy VARCHAR(20),
    after_seat_occupancy VARCHAR(20),
    before_vehicle_seat_id BIGINT,
    after_vehicle_seat_id BIGINT,
    failure_code VARCHAR(80),
    failure_reason VARCHAR(500),
    undo_request_id VARCHAR(36),
    undo_expected_version INTEGER,
    applied_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    undone_at TIMESTAMP(6) WITHOUT TIME ZONE,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT fk_wook_exit_apply_session FOREIGN KEY (session_id)
        REFERENCES wook_exit_session (session_id) ON DELETE CASCADE,
    CONSTRAINT fk_wook_exit_apply_record FOREIGN KEY (parking_record_id)
        REFERENCES parking_record (record_id) ON DELETE SET NULL,
    CONSTRAINT uk_wook_exit_apply_session_seq UNIQUE (session_id, source_seq),
    CONSTRAINT uk_wook_exit_apply_session_event_key UNIQUE (session_id, source_event_key)
);

-- 동일 세션·동일 주차 기록에 대한 실제 반영/되돌림은 최대 1건만 허용 (DB 레벨 멱등성 보장)
CREATE UNIQUE INDEX IF NOT EXISTS ux_wook_exit_apply_session_record_active
    ON wook_exit_apply_log (session_id, parking_record_id)
    WHERE parking_record_id IS NOT NULL AND apply_status IN ('APPLIED', 'UNDONE');

CREATE INDEX IF NOT EXISTS idx_wook_exit_apply_session_order
    ON wook_exit_apply_log (session_id, applied_at ASC, source_seq ASC);

COMMIT;
