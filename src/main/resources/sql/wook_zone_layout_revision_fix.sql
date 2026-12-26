-- public.wook_zone_layout_v2 누락 revision 컬럼 최소 보완 스크립트
-- 적용 대상: 기존 배치 데이터가 이미 존재하는 PostgreSQL DB (public 스키마)
-- 실행 방법 (예시):
--   psql -h 127.0.0.1 -p 5432 -U <db_user> -d chagok -f src/main/resources/sql/wook_zone_layout_revision_fix.sql
-- 동작:
--   - revision 컬럼이 없으면 BIGINT NOT NULL DEFAULT 1로 추가하며 기존 행에는 revision=1이 채워집니다.
--   - 이미 revision 컬럼이 존재하면 기존 데이터와 revision 값을 변경하지 않습니다 (멱등).
--   - 전체 마이그레이션이나 타 테이블 변경을 포함하지 않습니다.

BEGIN;

ALTER TABLE public.wook_zone_layout_v2
    ADD COLUMN IF NOT EXISTS revision BIGINT NOT NULL DEFAULT 1;

COMMIT;
