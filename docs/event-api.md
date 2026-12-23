# 테스트 쿠폰 이벤트 API

## 범위와 실행 구조

Spring 서버 한 대에서 운영하는 전역 테스트 이벤트 한 개입니다. Controller → Service → Repository → Model 계층을 따르며, 저장소는 JPA 테이블 대신 `ArrayBlockingQueue`와 Map을 사용합니다. 쿠폰은 `TEST-...` 형식의 시연용 코드이며 실제 주차 요금에는 적용하지 않습니다.

```
관리자 시작 → 회원 신청 → 메모리 큐 → EventWorker 객체 하나가 FIFO로 쿠폰 확보 → 최대 3개 풀 스레드가 병렬 처리 → 상태 저장 → 변경 시 SSE 전송
```

- 서버 시작 직후에는 READY 상태입니다. 관리자가 시작해야 OPEN이 됩니다.
- 모든 쿠폰이 발급되면 즉시 ENDED / SOLD_OUT으로 종료됩니다.
- 수동 종료는 ENDED / MANUAL입니다. 발급된 쿠폰 결과는 유지하고 남은 대기자는 EVENT_ENDED로 바꿉니다.
- 종료 후 다시 시작하면 새 eventId의 테스트 회차가 됩니다. 이전 회차의 큐·쿠폰 결과는 초기화됩니다.
- 서버 재시작 시 모든 이벤트 상태가 초기화됩니다. DB·Redis에 저장하지 않습니다.
- 앱 종료·SSE 연결 종료로 대기자를 제거하지 않습니다. 명시적인 취소 요청만 대기 취소로 처리합니다.
- 발급용 `@Scheduled`는 없습니다. 신청 또는 작업 완료 시 `EventWorker` 객체 하나가 빈 처리 슬롯에 작업을 배정합니다. 기본적으로 최대 3개 스레드가 서로 다른 신청을 처리하며, 할 일이 없으면 풀에서 대기합니다.
- 쿠폰 확보 순서는 서버 접수 순서(FIFO)이고 실제 발급 완료 순서는 병렬 실행에 따라 다를 수 있습니다. `발급 완료 수 + 처리 중 확보 수 <= 총 쿠폰 수`를 같은 저장소 잠금 안에서 보장합니다.
- 실제 발급은 기본적으로 지연 없이 진행합니다. `app.event.demo-processing-ms`는 순번 화면을 확인하기 위한 선택적 시연 설정이며 기본값은 0입니다.

## 파일 구조

```
event/
  config/       EventProperties, EventConfig
  controller/   AdminEventController, EventController
  model/        EventStatus, EventEndReason, QueueStatus, EventOperationException
    dto/        EventStartRequest, EventResponse, QueueResponse
  repository/   EventRepository, InMemoryEventRepository
  service/      EventService, EventWorker, EventStreamService
```

`EventRepository`는 메모리 저장소와 서비스 사이의 경계입니다. 추후 Redis를 구현할 때도 접수·상태 조회·원자적 발급이라는 같은 계약을 유지합니다. Redis 전환 시에는 Java 잠금에 의존하지 않고 Redis에서도 중복 확인·재고·상태 갱신을 원자적으로 처리해야 합니다.

## 권한

모든 요청에는 기존 로그인에서 발급받은 JWT를 사용합니다.

```
Authorization: Bearer <access token>
```

- `/api/admin/event`, `/api/admin/event/**`: ROLE_ADMIN. 기존 관리자 DB에도 존재해야 합니다.
- `/api/event`, `/api/event/**`: ROLE_MEMBER. 기존 회원 DB에 존재하고 ACTIVE여야 합니다.
- memberId를 입력받지 않고 로그인한 회원 ID를 사용합니다.
- 토큰 없음/잘못된 토큰은 401, 역할 불일치는 403입니다.

## 관리자 API

| 메서드 | 주소 | 설명 |
|---|---|---|
| POST | `/api/admin/event/start` | 이벤트 시작. body 생략 가능 |
| POST | `/api/admin/event/end` | 수동 종료 |
| GET | `/api/admin/event` | 수량·대기자·이벤트 상태 조회 |

시작 요청 예시:

```json
{
  "name": "선착순 테스트 쿠폰",
  "totalQuantity": 3
}
```

body를 생략하면 설정 파일의 이름과 수량을 사용합니다. 수량은 1~100000, 이름은 1~100자입니다.

진행 중 시작 요청을 반복해도 현재 회차를 반환하고 재고나 대기열을 초기화하지 않습니다. 종료된 상태에서 시작하면 새 회차를 만듭니다. 종료 API도 이미 끝난 이벤트를 다시 초기화하지 않습니다.

## 회원 API

| 메서드 | 주소 | 설명 |
|---|---|---|
| GET | `/api/event` | 현재 이벤트 정보 |
| POST | `/api/event/queue` | 신청. body 없음 |
| DELETE | `/api/event/queue` | 내 대기 취소 |
| GET | `/api/event/status` | 내 최신 상태 |
| GET | `/api/event/stream` | SSE 구독 |

신규 접수는 202, 같은 회원의 기존 접수/발급 결과 반환은 200입니다. 같은 회원의 요청이 동시에 들어와도 한 번만 등록합니다.

상태 응답의 주요 항목:

| 항목 | 의미 |
|---|---|
| event | 현재 회차 정보·수량·종료 이유 |
| status | 회원의 참여 상태 |
| ticketNumber | 서버가 접수를 확정한 순서의 고유 접수번호 |
| position | 현재 대기 순위. 대기가 끝나면 null |
| aheadCount | 내 앞의 대기자 수 |
| couponCode | 발급 완료 시 TEST-... 코드 |
| revision | 상태 변경 버전. 같은 서버 실행 중 계속 증가 |

참여 상태:

| 값 | 의미 |
|---|---|
| NOT_JOINED | 현재 회차에 아직 신청하지 않음 |
| WAITING | 대기 중 |
| ISSUED | 발급 완료 |
| CANCELLED | 직접 대기 취소 |
| SOLD_OUT | 대기 중 쿠폰 소진으로 종료 |
| EVENT_ENDED | 대기 중 관리자 수동 종료 |

이벤트 상태는 READY → OPEN → ENDED입니다. 회차를 다시 시작할 때만 새 eventId로 OPEN이 됩니다.

## 취소와 발급 순서

- WAITING만 취소할 수 있습니다. 이미 발급한 쿠폰의 취소는 409입니다.
- 취소 API를 반복해도 대기열이나 재고를 추가로 변경하지 않습니다.
- 취소 후 OPEN 상태에서 다시 신청하면 새 접수번호로 맨 뒤에 등록됩니다.
- 중간 취소자가 생기면 뒤쪽 회원의 position/aheadCount를 실제 큐를 기준으로 다시 계산합니다. ticketNumber는 바뀌지 않습니다.
- 접수·취소·발급 확정·관리자 종료는 같은 ReentrantLock을 사용합니다.
- 먼저 잠금 안에서 FIFO로 큐에서 신청을 꺼내 처리 중 Map에 등록하고 쿠폰 한 장을 확보합니다. 시연 대기/처리는 잠금 밖에서 수행하고, 발급 확정 시 잠금 안에서 확보 항목 제거·수량 증가·쿠폰 기록·소진 종료를 처리합니다.
- 서버 접수 확정 순서가 선착순 기준입니다. 사용자 기기의 버튼 클릭 시각으로 순서를 결정하지 않습니다.
- 처리 중인 신청도 발급 확정 전까지 외부 응답은 WAITING으로 유지하므로 기존 앱이 그대로 동작하고 취소도 가능합니다. waitingCount와 position은 처리 중 Map과 큐의 전체 미완료 신청을 접수번호 순서로 합쳐 계산합니다. queue-capacity도 이 전체 인원에 적용합니다.
- 시연 대기는 Condition.awaitNanos로 저장소 잠금을 놓고 기다립니다. 신청·취소·상태 조회는 계속 가능합니다.
- 워커는 eventId와 접수번호를 함께 확인합니다. 취소된 신청이나 이전 회차에서 기다리던 작업이 다음 회원 또는 새 회차의 쿠폰을 잘못 발급하지 않습니다.
- 새 회차나 취소 시 해당 작업의 대기를 깨워 유효성을 확인합니다. 확보 취소는 재고를 반환하며 다음 대기자를 승격할 수 있습니다. 이전 회차의 작업은 새 회차 재고를 소비하지 않습니다.
- 실행기 거절/작업 중단으로 확보를 반환할 때도 원래 접수 순서로 큐에 되돌립니다. 처리 중인 세 작업 중 하나가 먼저 끝나더라도 남은 두 작업이 확보한 쿠폰을 뒤 신청자가 가져갈 수 없습니다.
- remainingQuantity는 미발급 수량으로, 처리 중 확보 수량도 포함합니다. 새로 확보 가능한 수량은 `totalQuantity - issuedQuantity - 처리 중 확보 수`입니다.

## SSE

`GET /api/event/stream`에 JWT와 `Accept: text/event-stream`을 보내 연결합니다.

이벤트 이름은 `queue-status`이고 data는 `/api/event/status`와 같은 형태의 JSON입니다. 이벤트 id는 `<eventId>:<revision>`입니다.

- 연결 직후 현재 상태를 전송합니다. 재연결도 최신 스냅샷을 보내므로 이전 순번·발급 결과를 복구할 수 있습니다.
- 과거 이벤트 로그 재생 방식이 아니라 최신 상태 복구 방식입니다.
- 이벤트 시작·접수·취소·발급·종료 직후 최신 상태를 전송합니다. 전체 상태를 주기적으로 조회하는 작업은 없습니다.
- 느린 연결은 전송 중 발생한 변경을 최신 스냅샷 하나로 합쳐 이어서 보냅니다. 모든 중간 순번을 재생하는 방식은 아니며, 최종 발급·품절 결과가 다음 변경을 기다리다가 누락되지 않도록 처리합니다.
- 변경이 없으면 기본 15초 간격으로 comment heartbeat를 보냅니다.
- 여러 연결은 회원별로 구분해 관리하며 기본 3개까지 허용합니다.
- 끊긴 연결은 알림 보관소에서만 제거합니다. 대기열과 발급 결과는 유지합니다.
- SSE 전송은 발급 워커와 별도의 제한된 스레드풀에서 실행합니다. 같은 연결에는 전송 작업을 중첩해서 쌓지 않습니다.
- 전송 풀의 용량을 초과하면 해당 연결을 종료합니다. 클라이언트는 재연결 또는 상태 조회로 최신 결과를 복원합니다.
- 클라이언트는 eventId가 달라지면 새 회차로 처리하고, 같은 회차에서는 오래된 revision으로 화면을 되돌리지 않도록 하면 됩니다.
- 서버 종료 시 SSE 연결을 완료 처리합니다.

## 설정

| 속성 | 기본값 | 의미 |
|---|---|---|
| app.event.default-name | 차곡 테스트 쿠폰 | 기본 이름 |
| app.event.default-quantity | 3 | 기본 발급 수량. 관리자 시작 요청의 수량이 우선 |
| app.event.queue-capacity | 1000 | 최대 동시 대기자 수 |
| app.event.worker-threads | 3 | 동시에 배정할 발급 작업 수 / 스레드풀 크기 |
| app.event.demo-processing-ms | 0 | 시연용 건당 처리 시간(ms). 0~60000 |
| app.event.sse-timeout-ms | 1800000 | 연결 유지 제한 |
| app.event.sse-heartbeat-ms | 15000 | 하트비트 간격 |
| app.event.max-connections-per-member | 3 | 회원별 연결 제한 |

위 표는 `EventProperties`의 기본값입니다. 프로젝트 `application.properties`에서는 대기열 용량을 100명으로 설정하고 있습니다. `process-batch-size`, `process-interval-ms`, `sse-publish-interval-ms`는 제거된 설정이며 새 워커에서는 사용하지 않습니다. 프로젝트의 다른 기능과 SSE 연결 유지용 heartbeat 스케줄러는 별개로 유지합니다.

### 실제 처리 속도로 테스트

```properties
app.event.demo-processing-ms=0
```

인위적인 지연 없이 신청 즉시 최대 3건을 병렬 처리합니다. 참여자가 적으면 대기 순번을 눈으로 보기 전에 발급될 수 있습니다. 쿠폰 수량·참여자 수·동시 요청량을 늘려 접수 순서대로 재고가 확보되고 초과 발급되지 않는지 검증합니다. 최대 대기열 용량을 초과하면 일부 요청이 503을 받는 것이 정상입니다.

### 순번 화면 시연

현재 설정은 `app.event.demo-processing-ms=${EVENT_DEMO_PROCESSING_MS:0}`입니다. 실행 환경에 `EVENT_DEMO_PROCESSING_MS=1500`을 지정하거나 해당 속성 값을 1500으로 바꾸고 Spring을 재시작합니다.

```properties
app.event.demo-processing-ms=1500
```

다음은 worker-threads=3, 시연 처리 시간 1500ms이고 다섯 명 모두 첫 발급 전에 접수됐으며 쿠폰이 세 장인 예시입니다. 실제 시각과 완료 순서는 스레드 실행과 네트워크 상황에 따라 달라집니다.

| 경과 시간 | 결과 |
|---|---|
| 약 0초 | 접수 순서대로 앞의 3명 쿠폰 확보 후 각각 별도 스레드에서 처리. 나머지는 대기 |
| 약 1.5초 전후 | 앞의 3명이 차례는 달라도 ISSUED로 확정. 마지막 확정 시 ENDED/SOLD_OUT, 나머지 두 명은 SOLD_OUT |

worker-threads=1로 설정하면 단일 스레드 순차 처리도 가능합니다. 그때는 약 1.5초/3초/4.5초에 한 명씩 완료됩니다. 쿠폰 수량과 스레드 수는 서로 독립된 설정입니다.

네 번째·다섯 번째에 추가 1.5초를 적용하지 않습니다. 이미 소진된 재고를 기다리게 하지 않습니다. 혼자 신청해도 시연 모드에서는 자신의 처리 시간 1.5초가 필요합니다. 이 설정은 실제 서비스의 처리 비용을 의미하지 않으며 부하 테스트에는 0을 사용합니다.

## Postman 확인 순서

1. 기존 관리자 로그인으로 관리자 JWT를 받습니다.
2. 관리자 JWT로 POST `/api/admin/event/start`를 호출합니다. 수량은 2~3장으로 시작하면 됩니다.
3. 서로 다른 ACTIVE 회원 JWT를 준비해 POST `/api/event/queue`를 호출합니다.
4. GET `/api/event/status` 또는 SSE에서 순번을 확인합니다.
5. 중간 회원이 DELETE `/api/event/queue`를 호출하면 뒤쪽 순위가 앞으로 이동합니다.
6. 수량만큼 발급되면 관리자 조회가 ENDED / SOLD_OUT인지 확인합니다.
7. 대기자가 있을 때 POST `/api/admin/event/end`를 호출하면 수동 종료를 확인할 수 있습니다.

## 주요 오류

| 코드 | 상황 |
|---|---|
| 400 | 시작 요청 이름·수량 또는 JSON 형식 오류 |
| 401 | JWT 오류, 삭제되어 존재하지 않는 계정 |
| 403 | 역할 불일치, ACTIVE가 아닌 회원 |
| 409 | 진행 중 이벤트 없음, 이미 발급한 신청 취소, 종료된 신청 취소 |
| 429 | 회원별 SSE 연결 한도 초과 |
| 503 | 대기열 정원 초과, 발급 워커 종료 중 또는 SSE 전송 작업 혼잡 |

## 테스트

```powershell
.\gradlew.bat test bootJar
```

테스트는 실제 서비스 DB를 변경하지 않습니다. 저장소 테스트는 동시 신청·처리, 확보 수량 제한, 확보 취소·반환 순서, 처리 중 인원을 포함한 정원, 취소 경합과 순위를 검증합니다. 워커 테스트는 실제 3개 스레드의 동시 실행, 1000명 접수/100장 발급, 중복 신청, 작업 인계 순간의 신청 경합, 취소·새 회차 전환과 종료 시 중단을 검증합니다. 세 번째 작업이 먼저 완료돼도 네 번째가 앞선 두 신청의 쿠폰을 가져갈 수 없는지도 확인합니다.

HTTP 테스트는 실제 JWT 필터와 임시 웹 서버를 사용하고 계정 조회 저장소를 mock으로 대체합니다. 결정적인 순번 검증을 위해 확보된 작업을 테스트 실행기에 모은 뒤 실제 발급 코드를 실행합니다. 별도 워커 테스트에서는 실제 스레드풀을 사용합니다. SSE 테스트는 느린 전송 중 도착한 최종 결과의 후속 전송과 전송 거절 시 연결 정리를 검증합니다.
