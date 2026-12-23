# 위반 주차 목록 연동

- `GET /get_violationRecords`: 관리자 JWT 필요. DB에서 관리자의 현재 지점을 조회하고 그 지점의 `NEEDS_CHECK` 기록만 반환합니다. 입차 날짜 제한은 없습니다.
- 응답 필드: `recordId`, `branchId`, `branchName`, `floorName`, `zoneName`, `seatNo`, `plateNumber`, `status`, `detectedAt`, `detectedAtEstimated`.
- 주차면이 없으면 위치 필드는 `null`입니다. `vehicle.seat`로 추정하지 않고 해당 주차 기록의 `seat`만 사용합니다.
- `detectedAt`은 `status_changed_at`을 한국 시각 오프셋(+09:00)과 함께 반환합니다. 새 기록 생성 또는 실제 status 변경 때 기록하며 같은 status의 반복 전송이나 주차면 정보 변경은 시각을 초기화하지 않습니다.
- 기존 기록은 실제 상태 변경 시각을 복구할 수 없어 `updated_at`(없으면 `entry_time`)으로 보완하고 `detectedAtEstimated: true`를 반환합니다.
- 현재 설정 `spring.jpa.hibernate.ddl-auto=update`에서는 Spring 재시작 시 nullable `parking_record.status_changed_at` 컬럼이 추가됩니다. DDL 자동 반영을 끈 환경에서는 아래 SQL을 먼저 실행합니다.

```sql
ALTER TABLE parking_record ADD COLUMN IF NOT EXISTS status_changed_at timestamp;
```

상태 변경은 기존 API를 사용합니다. 담당 지점 관리자만 변경할 수 있습니다.

```http
PATCH /patch_record?recordId=63
Authorization: Bearer <관리자 JWT>
Content-Type: application/json

{"status":"NEEDS_CHECK"}
```

React 위반 주차 페이지의 왼쪽 목록만 응답 완료 후 5초마다 재조회합니다. `PARKED`, `EXITED`, `ENTERED`로 바뀌면 다음 조회에서 제외됩니다. DB에 별도 조치 이력이 없어 목록의 조치 단계는 `접수`로 표시합니다. 상세 위반 사유가 DB에 없으므로 유형은 `확인 필요`로 표시합니다.

오른쪽 CCTV·타임라인·조치 버튼·오늘 요약과 전역 사이드바의 위반 건수는 기존 프로토타입 데이터를 유지합니다. 오른쪽 버튼은 화면의 예시 단계와 타임라인만 바꾸며 실제 알림 발송이나 DB 변경을 요청하지 않습니다. 실제 목록이 비어 있거나 조회 오류가 있어도 오른쪽 프로토타입은 계속 표시합니다.

DB 도구에서 직접 시연할 때는 상태 변경 시각도 같이 지정해야 합니다. Java 코드를 거치지 않는 UPDATE에는 JPA 상태 변경 로직이 실행되지 않습니다.

```sql
UPDATE parking_record
SET status = 'NEEDS_CHECK',
    status_changed_at = CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul',
    updated_at = CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul'
WHERE record_id = 63;
```

검증: `./gradlew test --tests '*ViolationRecordIntegrationTest'`는 H2 메모리 DB만 사용합니다. React는 `npm test`, `npm run build`, 수정 파일 대상 ESLint로 확인합니다.
