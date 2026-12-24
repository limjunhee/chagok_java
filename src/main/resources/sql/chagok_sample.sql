-- Active: 1796358179904@@127.0.0.1@5432
-- PostgreSQL용 주차장 샘플 데이터
-- JPA 엔티티로 테이블을 생성한 빈 개발용 DB에서 한 번 실행하세요.
-- 데이터 입력 후 9개 테이블의 ID 시퀀스를 다음 사용 가능한 값으로 설정합니다.
-- 입출차 기록과 결제 내역(2026-12-01 ~ 2027-01-31)은 파일 맨 아래에서 만듭니다.
-- 기본 키를 명시하므로 빈 테스트 DB에서 한 번 실행하는 것을 전제로 합니다.
-- 운영 시간 컬럼은 open_time, close_time으로 나누어 사용합니다.
-- Vehicle.seat_id에는 차량의 현재 주차면을 저장합니다.
-- NEEDS_CHECK 예시는 차량이 식별되었지만 주차면이 확인되지 않은 경우입니다.


SET client_encoding = 'UTF8';
BEGIN;

-- Branch (3 rows)
INSERT INTO branch (branch_id, branch_code, name, address, open_time, close_time, status, updated_at) VALUES
    (1, 'GN001', '강남점', '서울특별시 강남구 테헤란로 123', '10:30:00', '20:00:00', 'OPERATING', '2026-11-20 09:00:00'),
    (2, 'PG002', '판교점', '경기도 성남시 분당구 판교역로 45', '10:30:00', '21:00:00', 'OPERATING', '2026-11-20 09:00:00'),
    (3, 'BS003', '부산점', '부산광역시 해운대구 센텀남대로 67', '10:30:00', '20:00:00', 'PAUSED', '2026-11-25 18:30:00');

-- Parking_floor (7 rows)
INSERT INTO parking_floor (floor_id, branch_id, floor_name, floor_order, floor_type, is_active, description, updated_at) VALUES
    (1, 1, 'B1', -1, 'VIP_ONLY', TRUE, 'VIP 전용층', '2026-11-20 09:00:00'),
    (2, 1, 'B2', -2, 'NORMAL', TRUE, '일반 주차층', '2026-11-20 09:00:00'),
    (3, 1, 'B3', -3, 'NORMAL', TRUE, '일반 주차층', '2026-11-20 09:00:00'),
    (4, 2, 'B1', -1, 'NORMAL', TRUE, '일반 주차층', '2026-11-20 09:00:00'),
    (5, 2, 'B2', -2, 'NORMAL', TRUE, '일반 주차층', '2026-11-20 09:00:00'),
    (6, 3, 'B1', -1, 'NORMAL', TRUE, '일반 주차층', '2026-11-20 09:00:00'),
    (7, 3, 'B2', -2, 'NORMAL', TRUE, '일반 주차층', '2026-11-20 09:00:00');

-- Parking_zone (14 rows)
INSERT INTO parking_zone (zone_id, floor_id, zone_name, is_active, description, updated_at) VALUES
    (1, 1, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (2, 1, 'B', TRUE, '전기차 충전 구역', '2026-11-20 09:00:00'),
    (3, 2, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (4, 2, 'B', TRUE, '전기차 충전 구역', '2026-11-20 09:00:00'),
    (5, 3, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (6, 3, 'B', TRUE, '전기차 충전 구역', '2026-11-20 09:00:00'),
    (7, 4, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (8, 4, 'B', TRUE, '전기차 충전 구역', '2026-11-20 09:00:00'),
    (9, 5, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (10, 5, 'B', FALSE, '구역 정비 중', '2026-11-20 09:00:00'),
    (11, 6, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (12, 6, 'B', TRUE, '전기차 충전 구역', '2026-11-20 09:00:00'),
    (13, 7, 'A', TRUE, '엘리베이터 인접', '2026-11-20 09:00:00'),
    (14, 7, 'B', TRUE, '전기차 충전 구역', '2026-11-20 09:00:00');

-- Parking_seat (42 rows)
INSERT INTO parking_seat (seat_id, zone_id, seat_no, seat_type, is_active, occupancy_status, last_detected_at, updated_at) VALUES
    (1, 1, 'A-01', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (2, 1, 'A-02', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (3, 1, 'A-03', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (4, 2, 'B-01', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (5, 2, 'B-02', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (6, 2, 'B-03', 'EV', FALSE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (7, 3, 'A-01', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (8, 3, 'A-02', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (9, 3, 'A-03', 'NORMAL', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (10, 4, 'B-01', 'EV', TRUE, 'OCCUPIED', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (11, 4, 'B-02', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (12, 4, 'B-03', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (13, 5, 'A-01', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (14, 5, 'A-02', 'NORMAL', TRUE, 'OCCUPIED', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (15, 5, 'A-03', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (16, 6, 'B-01', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (17, 6, 'B-02', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (18, 6, 'B-03', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (19, 7, 'A-01', 'NORMAL', TRUE, 'OCCUPIED', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (20, 7, 'A-02', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (21, 7, 'A-03', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (22, 8, 'B-01', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (23, 8, 'B-02', 'EV', TRUE, 'OCCUPIED', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (24, 8, 'B-03', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (25, 9, 'A-01', 'NORMAL', TRUE, 'OCCUPIED', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (26, 9, 'A-02', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (27, 9, 'A-03', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (28, 10, 'B-01', 'EV', FALSE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (29, 10, 'B-02', 'EV', FALSE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (30, 10, 'B-03', 'EV', FALSE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (31, 11, 'A-01', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (32, 11, 'A-02', 'NORMAL', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (33, 11, 'A-03', 'NORMAL', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (34, 12, 'B-01', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (35, 12, 'B-02', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (36, 12, 'B-03', 'EV', TRUE, 'EMPTY', '2026-11-26 15:00:00', '2026-11-26 15:00:00'),
    (37, 13, 'A-01', 'NORMAL', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (38, 13, 'A-02', 'NORMAL', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (39, 13, 'A-03', 'NORMAL', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (40, 14, 'B-01', 'EV', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (41, 14, 'B-02', 'EV', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00'),
    (42, 14, 'B-03', 'EV', TRUE, 'UNKNOWN', NULL, '2026-11-20 09:00:00');

-- Vehicle (35 rows): 1·7·8번은 번호판 인식 시연 영상에 나오는 차라 주차 기록을 만들지 않고, 33~35번이 그 기록을 대신 가진다
INSERT INTO vehicle (vehicle_id, plate_number, vehicle_size, vehicle_type, updated_at, seat_id) VALUES
    (1, '12가 3456', '소', 'NORMAL', '2026-11-26 14:10:00', NULL),
    (2, '13나 3529', '중', 'EV', '2026-11-26 14:10:00', 10),
    (3, '14다 3602', '대', 'NORMAL', '2026-11-26 14:10:00', 14),
    (4, '15라 3675', '소', 'NORMAL', '2026-11-26 14:10:00', 19),
    (5, '16마 3748', '중', 'EV', '2026-11-26 14:10:00', 23),
    (6, '17버 3821', '대', 'NORMAL', '2026-11-26 14:10:00', 25),
    (7, '18서 3894', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (8, '19아 3967', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (9, '20자 4040', '대', 'EV', '2026-11-20 09:00:00', NULL),
    (10, '21하 4113', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (11, '22가 4186', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (12, '23나 4259', '대', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (13, '24다 4332', '소', 'EV', '2026-11-20 09:00:00', NULL),
    (14, '25라 4405', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (15, '26마 4478', '대', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (16, '27버 4551', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (17, '28서 4624', '중', 'EV', '2026-11-20 09:00:00', NULL),
    (18, '29아 4697', '대', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (19, '30자 4770', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (20, '31하 4843', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (21, '32가 4916', '대', 'EV', '2026-11-20 09:00:00', NULL),
    (22, '33나 4989', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (23, '34다 5062', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (24, '35라 5135', '대', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (25, '36마 5208', '소', 'EV', '2026-11-20 09:00:00', NULL),
    (26, '37버 5281', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (27, '38서 5354', '대', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (28, '39아 5427', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (29, '40자 5500', '중', 'EV', '2026-11-20 09:00:00', NULL),
    (30, '41하 5573', '대', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (31, '34바 5678', '중', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (32, '78나 9012', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (33, '42가 5646', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (34, '43나 5719', '소', 'NORMAL', '2026-11-20 09:00:00', NULL),
    (35, '44다 5792', '중', 'NORMAL', '2026-11-20 09:00:00', NULL);

-- Member (29 rows)
INSERT INTO member (member_id, login_id, password, name, phone, grade, status, updated_at) VALUES
    (2, 'user01', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '김민수', '010-0000-0001', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (3, 'user02', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '이서연', '010-0000-0002', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (4, 'user03', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '박지훈', '010-0000-0003', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (5, 'user04', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '최유나', '010-0000-0004', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (6, 'user05', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '정하준', '010-0000-0005', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (7, 'user06', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '윤서준', '010-0000-0006', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (8, 'user07', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '한지우', '010-0000-0007', 'NORMAL', 'DORMANT', '2026-11-20 09:00:00'),
    (9, 'user08', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '오지민', '010-0000-0008', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (10, 'user09', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '임도윤', '010-0000-0009', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (11, 'user10', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '강수아', '010-0000-0010', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (12, 'user11', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '배현우', '010-0000-0011', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (13, 'user12', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '조은서', '010-0000-0012', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (14, 'user13', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '신예린', '010-0000-0013', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (15, 'user14', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '장시우', '010-0000-0014', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (16, 'user15', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '문채원', '010-0000-0015', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (17, 'user16', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '서준호', '010-0000-0016', 'VIP', 'DORMANT', '2026-11-20 09:00:00'),
    (18, 'user17', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '권나연', '010-0000-0017', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (19, 'user18', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '송민재', '010-0000-0018', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (20, 'user19', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '류하은', '010-0000-0019', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (21, 'user20', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '백승우', '010-0000-0020', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (22, 'user21', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '남지호', '010-0000-0021', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (23, 'user22', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '심유진', '010-0000-0022', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (24, 'user23', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '노건우', '010-0000-0023', 'NORMAL', 'DORMANT', '2026-11-20 09:00:00'),
    (25, 'user24', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '안소희', '010-0000-0024', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (26, 'user25', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '유태민', '010-0000-0025', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (27, 'user26', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '고은채', '010-0000-0026', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (28, 'user27', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '홍서윤', '010-0000-0027', 'VIP', 'ACTIVE', '2026-11-20 09:00:00'),
    (29, 'user28', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '전우진', '010-0000-0028', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00'),
    (30, 'user29', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '민지안', '010-0000-0029', 'NORMAL', 'ACTIVE', '2026-11-20 09:00:00');

-- Register (29 rows): 회원 한 명당 차량은 하나만 등록
INSERT INTO register (register_id, vehicle_id, member_id, registered_at) VALUES
    (1, 1, 2, '2026-11-22 15:30:00'),
    (2, 2, 3, '2026-11-22 15:30:00'),
    (3, 3, 4, '2026-11-22 15:30:00'),
    (4, 4, 5, '2026-11-22 15:30:00'),
    (5, 5, 6, '2026-11-22 15:30:00'),
    (6, 6, 7, '2026-11-22 15:30:00'),
    (7, 7, 8, '2026-11-22 15:30:00'),
    (8, 8, 9, '2026-11-22 15:30:00'),
    (9, 9, 10, '2026-11-22 15:30:00'),
    (10, 10, 11, '2026-11-22 15:30:00'),
    (11, 11, 12, '2026-11-22 15:30:00'),
    (12, 12, 13, '2026-11-22 15:30:00'),
    (13, 13, 14, '2026-11-22 15:30:00'),
    (14, 14, 15, '2026-11-22 15:30:00'),
    (15, 15, 16, '2026-11-22 15:30:00'),
    (16, 16, 17, '2026-11-22 15:30:00'),
    (17, 17, 18, '2026-11-22 15:30:00'),
    (18, 18, 19, '2026-11-22 15:30:00'),
    (19, 19, 20, '2026-11-22 15:30:00'),
    (20, 20, 21, '2026-11-22 15:30:00'),
    (21, 21, 22, '2026-11-22 15:30:00'),
    (22, 22, 23, '2026-11-22 15:30:00'),
    (23, 23, 24, '2026-11-22 15:30:00'),
    (24, 2, 25, '2026-11-24 10:00:00'),
    (25, 31, 26, '2026-11-24 10:00:00'),
    (26, 32, 27, '2026-11-24 10:00:00'),
    (27, 33, 28, '2026-11-24 10:00:00'),
    (28, 34, 29, '2026-11-24 10:00:00'),
    (29, 35, 30, '2026-11-24 10:00:00');

-- Parking_record, Payment: 파일 맨 아래에서 2026-12-01 ~ 2027-01-31 기록을 만든다

-- Admin (4 rows)
INSERT INTO admin (admin_id, branch_id, name, login_id, password, updated_at) VALUES
    (1, 1, '강민수', 'admin01', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '2026-11-20 09:00:00'),
    (2, 2, '홍길동', 'admin02', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '2026-11-20 09:00:00'),
    (3, 2, '김이박', 'admin03', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '2026-11-20 09:00:00'),
    (4, 3, '손지수', 'admin04', '$2a$10$S.eqw2.jlqXeT8dlUIxAXeQLGOLIM8eev2426L5zFsDfbSX8BYdIy', '2026-11-20 09:00:00');

-- Fee_policy (3 rows) 지점별 요금: 회차 30분 무료, 10분당 1000원, 하루 최대 30000원, 결제 후 15분 유예, 회원 60분·VIP 120분 무료
INSERT INTO fee_policy (policy_id, branch_id, grace_free_minutes, unit_minutes, unit_price, daily_max, exit_grace_minutes, member_free_minutes, vip_free_minutes, updated_at) VALUES
    (1, 1, 30, 10, 1000, 30000, 15, 60, 120, '2026-11-20 09:00:00'),
    (2, 2, 30, 10, 1000, 30000, 15, 60, 120, '2026-11-20 09:00:00'),
    (3, 3, 30, 10, 1000, 30000, 15, 60, 120, '2026-11-20 09:00:00');

-- 샘플에 사용한 ID 다음부터 자동 생성되도록 시퀀스 동기화
SELECT setval(pg_get_serial_sequence('branch', 'branch_id'), COALESCE(MAX(branch_id), 0) + 1, false) FROM branch;
SELECT setval(pg_get_serial_sequence('parking_floor', 'floor_id'), COALESCE(MAX(floor_id), 0) + 1, false) FROM parking_floor;
SELECT setval(pg_get_serial_sequence('parking_zone', 'zone_id'), COALESCE(MAX(zone_id), 0) + 1, false) FROM parking_zone;
SELECT setval(pg_get_serial_sequence('parking_seat', 'seat_id'), COALESCE(MAX(seat_id), 0) + 1, false) FROM parking_seat;
SELECT setval(pg_get_serial_sequence('vehicle', 'vehicle_id'), COALESCE(MAX(vehicle_id), 0) + 1, false) FROM vehicle;
SELECT setval(pg_get_serial_sequence('member', 'member_id'), COALESCE(MAX(member_id), 0) + 1, false) FROM member;
SELECT setval(pg_get_serial_sequence('register', 'register_id'), COALESCE(MAX(register_id), 0) + 1, false) FROM register;
SELECT setval(pg_get_serial_sequence('parking_record', 'record_id'), COALESCE(MAX(record_id), 0) + 1, false) FROM parking_record;
SELECT setval(pg_get_serial_sequence('admin', 'admin_id'), COALESCE(MAX(admin_id), 0) + 1, false) FROM admin;
SELECT setval(pg_get_serial_sequence('fee_policy', 'policy_id'), COALESCE(MAX(policy_id), 0) + 1, false) FROM fee_policy;

-- 입출차 기록과 결제 내역: 2026-12-01 ~ 2027-01-31, 세 지점 모두
-- 날짜와 대수는 고정이라 언제 실행해도 같다. 아래 두 가지만 실행한 시각에 맞춰 달라진다.
--   지금 주차장에 있는 차 (맨 아래 INSERT, 그 시각에 아직 안 나간 차)
--   번호판 확인이 필요한 기록 (강남점은 이번 주 월~수 하루 1건 + 밀린 기록 2건, 판교점 1건)
-- 아직 오지 않은 날짜의 기록은 모두 출차까지 끝난 것으로 넣는다.
-- 앱의 '내 결제 내역'은 날짜를 거르지 않아서 미래 날짜의 결제도 보인다.
-- 요금: 30분 이내 무료, 일반 회원 60분·VIP 120분 무료, 10분당 1,000원, 하루 최대 30,000원 (위 Fee_policy와 같게)
-- 결제 내역의 payment_key는 가짜 값이라 관리자 화면에서 환불하면 토스가 거절한다.
SET LOCAL TIME ZONE 'Asia/Seoul';
with v as (
  -- 차량마다 처음 등록한 회원의 등급 (회원이 아니면 null)
  -- 시연 영상에 나오는 1·7·8번(12가 3456, 18서 3894, 19아 3967)은 빼고, 그 순서에 33·34·35번을 넣는다
  select vehicle_id, plate_number, vehicle_type, member_id, grade,
    row_number() over (order by case vehicle_id when 33 then 1 when 34 then 7 when 35 then 8 else vehicle_id end)-1 rn, count(*) over () n
  from (select distinct on (vh.vehicle_id) vh.vehicle_id, vh.plate_number, vh.vehicle_type, m.member_id, m.grade
        from vehicle vh
        -- 31, 32번은 번호판 인식 시연용 차량이라 결제 기록 없이 짧게 머문 것으로 만든다
        left join register g on g.vehicle_id = vh.vehicle_id and vh.vehicle_id not in (31, 32)
        left join member m on m.member_id = g.member_id
        where vh.vehicle_id not in (1, 7, 8)
        order by vh.vehicle_id, g.registered_at) owner),
-- 강남점 미정산 예시(i=3)에 쓸 비회원 차량: 회원 차량은 60분까지 무료라 40분 주차로는 미정산이 되지 않는다
guest as (select vehicle_id, plate_number, vehicle_type, row_number() over (order by vehicle_id)-1 rn, count(*) over () n from v where grade is null),
-- 주(월요일)마다 강남점에 하루 몇 대 들어오는지(월~일), 어느 요일에 비회원 미정산이 1건 있는지 (0 = 월요일)
weeks(monday, counts, unpaid_days) as (values
  (date '2026-11-30', array[ 7, 8, 8, 9,11,16,14], array[2,5]),
  (date '2026-12-07', array[ 8, 8, 9, 9,12,17,15], array[0,3,5]),
  (date '2026-12-14', array[ 8, 9,10, 9,13,19,17], array[1,3,4,6]),
  (date '2026-12-21', array[10,10,11,11,14,21,19], array[0,1,2,3,4,5,6]),
  (date '2026-12-28', array[11,12,12,10,14,20,18], array[2,5]),
  (date '2027-01-04', array[ 9, 9,10,10,13,18,16], array[0,4]),
  (date '2027-01-11', array[ 9,10,10,11,14,19,17], array[1,3,6]),
  (date '2027-01-18', array[ 8, 9, 9,10,12,18,15], array[2,4]),
  (date '2027-01-25', array[ 9, 9,10,11,13,19,16], array[0,3,5])),
-- 지점별 대수: 판교점은 강남점의 40%, 부산점은 30% 정도
-- i는 하루 안에서 지점끼리 겹치지 않는 번호(1~32)라, 같은 차가 하루에 두 지점에 들어가지 않는다. j는 지점 안에서의 순서
slot as (
  select 1 as branch_id, monday, d, i, i as j, 0 as shift, d = any(unpaid_days) and i = 3 as unpaid
  from weeks cross join generate_series(0,6) d cross join lateral generate_series(1, counts[d+1]) i
  union all
  select 2, monday, d, 21+j, j, 11, d in (2,5)
  from weeks cross join generate_series(0,6) d cross join lateral generate_series(1, least(6, greatest(3, round(counts[d+1]*0.4)::int))) j
  union all
  select 3, monday, d, 27+j, j, 23, d = 4
  from weeks cross join generate_series(0,6) d cross join lateral generate_series(1, least(5, greatest(2, round(counts[d+1]*0.3)::int))) j),
plan as (
  select branch_id, monday, d, i, unpaid,
    monday::timestamp + d*interval '1 day' + (d*3 + shift)*interval '1 minute'
    -- 들어오는 시각(0시부터 몇 분). 번호가 작은 것부터 쓰므로 대수가 적은 날에도 붐비는 시간은 비슷하다
    + case
        when d < 5 then (array[845,690,730,1085,920,1045,640,860,970,1100,665,795,755,1065])[j]
        else greatest(605, (array[905,850,740,965,795,920,670,865,1025,930,815,980,875,760,1085,635,940,785,695,842,995])[j]
          - case when d = 6 then 60 else 0 end)  -- 일요일은 토요일보다 1시간 일찍 붐빈다
      end * interval '1 minute' as entry_t,
    -- 머문 시간(분): 주말로 갈수록 길고, 12월 초는 조금 짧다
    (array[60,95,40,130,75,110,55,150,85,120,45,70,100,65])[(j-1) % 14 + 1] + d*7 - case when monday < date '2026-12-14' then 6 else 0 end as mins,
    -- 차량 고르기: 매주 같은 차량을 써야 회원 비율이 같아져 요금 비교가 자연스럽다 (5칸씩 건너뛰어 회원·비회원을 섞음)
    (d*12 + i) * 5 as k
  from slot),
car as (
  select p.branch_id, p.monday, p.d, p.i, p.entry_t,
    coalesce(guest.vehicle_id, v.vehicle_id) as vehicle_id,
    coalesce(guest.plate_number, v.plate_number) as plate_number,
    coalesce(guest.vehicle_type, v.vehicle_type) as vehicle_type,
    case when guest.vehicle_id is null then v.member_id end as member_id,
    case when guest.vehicle_id is null then v.grade end as grade,
    case
      when guest.vehicle_id is not null or v.grade is not null then p.mins
      when p.branch_id <> 1 and p.unpaid and v.vehicle_id <= 30 then 40 + p.d*3  -- 판교점·부산점의 미정산 예시
      else 12 + (p.i*7 + p.d*3) % 17  -- 나머지 비회원은 12~28분만 머물다 나간다 (30분 이내 무료)
    end as mins
  from plan p
  join v on v.rn = p.k % v.n
  left join guest on p.branch_id = 1 and p.unpaid and guest.rn = p.d % guest.n
  where p.entry_t >= timestamp '2026-12-01' and p.entry_t < timestamp '2027-02-01'),
r as (
  select car.*,
    entry_t + mins*interval '1 minute' as exit_t,
    (entry_t < now()::timestamp and entry_t + mins*interval '1 minute' >= now()::timestamp) as inside,
    (branch_id = 1 and monday = date_trunc('week', now()::timestamp)::date and i = 8 and d < 3 and entry_t < now()::timestamp) as chk,
    -- 일부만 결제한 차량: 12월 19일(토) 강남점에 가장 오래 머문 회원 1대
    (branch_id = 1 and monday = date '2026-12-14' and d = 5 and grade is not null
      and row_number() over (partition by branch_id, monday, d order by (grade is not null) desc, mins desc, i) = 1) as part,
    case when mins <= 30 then mins when grade = 'VIP' then 120 when grade is not null then 60 else 0 end as free_mins
  from car),
bill as (
  -- 결제한 시점(입차 후 몇 분): 회원은 출차 3분 전, 일부만 결제한 차량은 40분 전, 비회원은 출차한 때
  select r.*, case when part then mins - 40 when grade is null then mins else least(mins, greatest(free_mins + 1, mins - 3)) end as pay_mins
  from r
  -- 2~6번 차량은 지금 주차 중(맨 아래 INSERT)이라 오늘 그 시간과 겹치는 기록은 뺀다
  where not (vehicle_id between 2 and 6 and entry_t::date = now()::date and exit_t > now()::timestamp - interval '2 hours')
  -- 다른 시연용 차량은 언제든 입차를 시험할 수 있게 주차장 안에 두지 않는다
    and not (vehicle_id in (31, 32) and inside)),
fee as (
  -- pay_fee: 결제한 때의 요금, fee: 기록에 남는 요금 (일부만 결제한 차량은 나갈 때까지의 요금)
  select bill.*,
    least(ceil(greatest(0, pay_mins - free_mins) / 10.0) * 1000, ceil(pay_mins / 1440.0) * 30000)::int as pay_fee,
    least(ceil(greatest(0, fee_mins - free_mins) / 10.0) * 1000, ceil(fee_mins / 1440.0) * 30000)::int as fee,
    -- 그날 그 지점에 들어온 순서대로 주차면을 돌려 쓴다 (전기차는 전기차 자리)
    row_number() over (partition by branch_id, entry_t::date, vehicle_type order by entry_t, vehicle_id)-1 as seat_order
  from bill
  cross join lateral (select case when part then mins else pay_mins end as fee_mins) f),
seat as (
  select f.branch_id, s.seat_id, s.seat_type, row_number() over (partition by f.branch_id, s.seat_type order by s.seat_id)-1 rn, count(*) over (partition by f.branch_id, s.seat_type) n
  from parking_seat s join parking_zone z on z.zone_id = s.zone_id join parking_floor f on f.floor_id = z.floor_id
  where s.is_active),
rec as (
  insert into parking_record(branch_id, seat_id, vehicle_id, entry_time, exit_time, status, fee_amount, payment_state, status_changed_at, updated_at)
  select fee.branch_id,
    case when chk or inside then null
      when seat.seat_id in (10, 14, 19, 23, 25) and entry_t::date = now()::date and exit_t > now()::timestamp - interval '2 hours' then null  -- 지금 차 있는 자리
      else seat.seat_id end,
    vehicle_id, entry_t,
    case when chk or inside then null else exit_t end,
    case when chk then 'NEEDS_CHECK' when inside then 'ENTERED' else 'EXITED' end,
    case when chk or inside then null else fee end,
    case when chk or inside then null when fee = 0 then 'FREE' when grade is null or part then 'UNPAID' else 'PAID' end,
    case when chk or inside then entry_t else exit_t end, case when chk or inside then entry_t else exit_t end
  from fee
  left join seat on seat.branch_id = fee.branch_id and seat.seat_type = fee.vehicle_type and seat.rn = fee.seat_order % seat.n
  order by entry_t, fee.branch_id
  returning record_id, vehicle_id, entry_time, payment_state)
insert into payment(order_id, order_name, record_id, member_id, amount, paid_until, status, payment_key, approved_at, created_at, updated_at)
select 'CHAGOK-demo-' || rec.record_id, '차곡 주차요금 ' || fee.plate_number, rec.record_id, fee.member_id, fee.pay_fee,
  pay_t, 'DONE', 'demo-' || rec.record_id, pay_t, pay_t, pay_t
from rec
join fee on fee.vehicle_id = rec.vehicle_id and fee.entry_t = rec.entry_time
cross join lateral (select fee.entry_t + fee.pay_mins*interval '1 minute' as pay_t) p
where rec.payment_state = 'PAID' or (fee.part and fee.pay_fee > 0)
order by rec.record_id;

-- 지금 주차장에 있는 차 5대 (위 Vehicle, Parking_seat의 현재 주차면과 같게)와 번호판 확인이 필요한 기록 3건
INSERT INTO parking_record (branch_id, seat_id, vehicle_id, entry_time, exit_time, status, status_changed_at, updated_at)
select branch_id, seat_id, vehicle_id, entry_t, null, status, entry_t, entry_t
from (select date_trunc('minute', now()::timestamp) as t, date_trunc('week', now()::timestamp) as monday) base
cross join lateral (values
  (1, 10, 2, t - interval '95 minutes', 'PARKED'),
  (1, 14, 3, t - interval '80 minutes', 'PARKED'),
  (2, 19, 4, t - interval '65 minutes', 'PARKED'),
  (2, 23, 5, t - interval '50 minutes', 'ENTERED'),
  (2, 25, 6, t - interval '35 minutes', 'ENTERED'),
  (1, null, 24, monday - interval '16 days' + interval '14 hours 25 minutes', 'NEEDS_CHECK'),
  (1, null, 26, monday - interval '16 days' + interval '14 hours 20 minutes', 'NEEDS_CHECK'),
  (2, null, 25, t - interval '1 day', 'NEEDS_CHECK')
) x(branch_id, seat_id, vehicle_id, entry_t, status);

COMMIT;
