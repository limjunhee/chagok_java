-- web20 회원과 차량번호 '1234'의 승인된 register 연결 및 push_installation 소속 확인 스크립트
-- - member.login_id = 'web20' 인 실제 회원과 replace(vehicle.plate_number, ' ', '') = '1234' 인
--   실제 차량이 모두 존재할 때만 트랜잭션 안에서 연결을 반영합니다.
-- - member_id = 20 이나 특정 vehicle_id를 가정하지 않고, 끝 네 자리가 1234인 다른 차량도 선택하지 않습니다.
-- - 없는 회원·차량·FCM 기기를 가짜로 생성하거나 다른 회원의 push_installation을 임의로 가져오지 않습니다.
-- - 재실행해도 (member_id, vehicle_id) 유니크 제약을 통해 중복 register를 만들지 않습니다.
-- - 발송용 fid나 인증 정보는 조회·출력하지 않습니다.

BEGIN;

DO $$
DECLARE
    v_member_id BIGINT;
    v_member_status VARCHAR(20);
    v_vehicle_id BIGINT;
    v_vehicle_count INTEGER;
    v_register_id BIGINT;
    v_installation_count INTEGER;
BEGIN
    -- 1. login_id = 'web20' 실제 회원 조회
    SELECT m.member_id, m.status
      INTO v_member_id, v_member_status
      FROM member m
     WHERE m.login_id = 'web20';

    IF v_member_id IS NULL THEN
        RAISE EXCEPTION '대상 회원(member.login_id = ''web20'')이 존재하지 않아 연결을 중단합니다.';
    END IF;

    IF v_member_status = 'WITHDRAWN' THEN
        RAISE EXCEPTION '대상 회원(member_id = %, login_id = ''web20'')은 탈퇴 상태입니다.', v_member_id;
    END IF;

    -- 2. 공백 제거 후 정확히 '1234' 인 실제 차량 조회
    SELECT count(*), min(v.vehicle_id)
      INTO v_vehicle_count, v_vehicle_id
      FROM vehicle v
     WHERE replace(v.plate_number, ' ', '') = '1234';

    IF v_vehicle_count = 0 THEN
        RAISE EXCEPTION '대상 차량(replace(plate_number, '' '', '''') = ''1234'')이 존재하지 않아 연결을 중단합니다.';
    END IF;

    IF v_vehicle_count > 1 THEN
        RAISE EXCEPTION '번호판 ''1234''에 일치하는 차량이 %건 존재하여 유일하게 선택할 수 없습니다.', v_vehicle_count;
    END IF;

    -- 3. register(member_id, vehicle_id) APPROVED 관계 생성 또는 상태 보정 (중복 방지)
    INSERT INTO register (member_id, vehicle_id, registered_at, status, processed_at, processed_by, reject_reason)
    VALUES (v_member_id, v_vehicle_id, now(), 'APPROVED', now(), NULL, NULL)
    ON CONFLICT (member_id, vehicle_id) DO UPDATE
        SET status = 'APPROVED',
            processed_at = COALESCE(register.processed_at, now()),
            reject_reason = NULL
    RETURNING register_id INTO v_register_id;

    -- 4. 해당 회원의 push_installation 연결 개수 확인 (다른 회원 기기를 임의로 변경하지 않음)
    SELECT count(*)
      INTO v_installation_count
      FROM push_installation p
     WHERE p.member_id = v_member_id;

    RAISE NOTICE '연결 완료: member_id=%, vehicle_id=%, register_id=%, push_installation_count=%',
        v_member_id, v_vehicle_id, v_register_id, v_installation_count;
END $$;

-- 5. 연결 결과 확인 (fid·비밀번호 등 민감 정보 제외)
SELECT m.member_id,
       m.login_id,
       v.vehicle_id,
       v.plate_number,
       r.register_id,
       r.status AS register_status,
       p.installation_id,
       p.platform,
       p.updated_at AS installation_updated_at
  FROM member m
  JOIN register r ON r.member_id = m.member_id
  JOIN vehicle v ON v.vehicle_id = r.vehicle_id
  LEFT JOIN push_installation p ON p.member_id = m.member_id
 WHERE m.login_id = 'web20'
   AND replace(v.plate_number, ' ', '') = '1234'
 ORDER BY p.updated_at DESC NULLS LAST, p.installation_id ASC;

COMMIT;
