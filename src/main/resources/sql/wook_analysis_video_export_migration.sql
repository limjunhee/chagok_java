-- 실시간 입차/출차 분석 영상 생성·다운로드(wook_analysis_video_export) PostgreSQL migration
-- 멱등 실행 가능, 기존 테이블·데이터 미변경.

BEGIN;

CREATE TABLE IF NOT EXISTS wook_analysis_video_export (
    export_id VARCHAR(36) PRIMARY KEY,
    analysis_type VARCHAR(16) NOT NULL
        CHECK (analysis_type IN ('entry', 'exit')),
    session_id VARCHAR(64) NOT NULL,
    admin_id BIGINT NOT NULL,
    branch_id BIGINT NOT NULL,
    result_hash VARCHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL
        CHECK (status IN ('QUEUED', 'RENDERING', 'READY', 'FAILED', 'EXPIRED')),
    progress INTEGER NOT NULL DEFAULT 0,
    output_file_path VARCHAR(500),
    output_size_bytes BIGINT,
    download_filename VARCHAR(120),
    error_code VARCHAR(80),
    error_message VARCHAR(500),
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    completed_at TIMESTAMP(6) WITHOUT TIME ZONE,
    expires_at TIMESTAMP(6) WITHOUT TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_wook_export_lookup
    ON wook_analysis_video_export (analysis_type, session_id, result_hash, status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_wook_export_status_expires
    ON wook_analysis_video_export (status, expires_at);

COMMIT;
