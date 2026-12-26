# SQL 파일 안내

이 폴더는 프로젝트에 필요한 핵심 SQL 파일 3개만 관리합니다.

## 파일별 용도

| 분류 | 파일 | 용도와 적용 조건 |
|---|---|---|
| 초기 구조 | [chagok_schema.sql](chagok_schema.sql) | 빈 DB에 기본 팀 공용 테이블과 `parking_zone_layout`, `wook_analysis_result_v2`를 생성합니다. |
| 샘플 데이터 | [chagok_sample.sql](chagok_sample.sql) | 비어 있는 개발 DB에 샘플 데이터를 한 번 입력할 때 사용합니다. |
| 추가 테이블 | [chagok_extra_tables.sql](chagok_extra_tables.sql) | 기존 DB에 추가 기능용 2개 테이블(`push_send_log`, `parking_zone_layout`)을 멱등하게 생성합니다. |

## 추가 테이블 설명

1. **`push_send_log`**: 관리자 공지(`NOTICE`)와 나가기 정산 안내(`NAGAGI_PAYMENT_REQUEST`)의 공용 FCM 발송 로그 (`push_installation`과 연결)
2. **`parking_zone_layout`**: 구역별 주차면 polygon 좌표 저장 (기존 `wook_zone_layout_v2`에서 이름 변경)

## 자동 실행 설정

[application.properties](../application.properties) 기준:

```properties
spring.sql.init.data-locations = classpath:sql/chagok_sample.sql
spring.sql.init.mode=never
spring.jpa.hibernate.ddl-auto=update
```

- SQL 초기화(`spring.sql.init.mode`)는 `never`이며, JPA `ddl-auto=update`가 엔티티 기준으로 스키마를 보완합니다.
- 나가기 결제 흐름 연동 패치는 [Spring 연동 문서](../../../../docs/nagagi-spring-integration.md)를 참고하세요.
