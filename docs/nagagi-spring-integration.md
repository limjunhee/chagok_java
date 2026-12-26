# 관리자 "나가기" 기존 Spring 흐름 최소 연결 패치 (미적용)

이 문서는 기존 파일을 직접 수정하지 않는 원칙에 따라, 신규 패키지 `com.example.chagok.nagagi`를 기존 결제(`PaymentService`) 및 보안(`SecurityConfig`) 흐름에 연결하기 위한 **최소 diff**를 정리합니다.

> **주의**: 아래 패치는 실제 파일에 **아직 적용되지 않았습니다.**
> 패치 적용 전까지는:
> - 관리자 "나가기" API(`/api/admin/nagagi/v1/**`), OCR 스트리밍, 스냅샷 저장, FCM 정산 요청, 관리자 최종 출차는 단독 동작합니다.
> - 기존 앱 요금 조회(`/get_myParking`, `/get_paymentFee`), 결제 준비(`/post_paymentReady`), 결제 승인(`/post_paymentConfirm`), 결제 복구(`PaymentRecoveryScheduler -> PaymentService.recoverProcessing`)는 아직 `NagagiPaymentIntegrationService`와 연결되지 않은 상태입니다.

---

## 1. `PaymentService.java` 연결 패치

대상 파일: `src/main/java/com/example/chagok/payment/service/PaymentService.java`

### 변경 요약
1. `NagagiPaymentIntegrationService` 의존성 추가 (생성자 주입).
2. `quote(ParkingRecordEntity, MemberEntity, LocalDateTime)`: `nagagiPaymentIntegrationService.quoteForApp(record, member, now)`로 위임.
   - 나가기 스냅샷이 있는 미종료 기록은 스캔 기준 `totalFee`와 `calculatedAt`을 고정 사용하고 기결제 금액 변화만 반영.
   - 스냅샷이 없는 차량은 기존 `now` 기준 계산과 동일하게 동작.
3. `ready(LoginUser, Long)`: `PaymentEntity.paidUntil`을 `now` 대신 `fee.getCalculatedAt()`으로 저장.
   - 스캔 스냅샷 차량은 스캔 기준 시각을 `paidUntil`에 기록, 미스캔 차량은 기존과 동일하게 `now`(또는 유예 기간 내 기존 `paidUntil`) 기록.
4. `confirm(LoginUser, String, String, Integer)`:
   - `READY -> PROCESSING` 전이 직전에 `nagagiPaymentIntegrationService.validateReadyOrderAgainstSnapshot(payment)` 호출.
     - 기존 발급된 `READY`/`PROCESSING` 주문의 금액을 뒤에서 임의 수정하지 않음.
     - 스캔 전에 발급된 오래된 `READY` 주문 금액이 스캔 스냅샷의 현재 미납액과 충돌하면 `409 Conflict`를 반환해 앱이 `/get_paymentFee` 재조회 후 `/post_paymentReady`(기존 READY 만료 + 스냅샷 금액으로 신규 주문 발급)를 수행하도록 유도.
   - 3단계 `DONE` 저장 트랜잭션 안에서 `refreshPaymentState(done.getRecord())` 직후 `nagagiPaymentIntegrationService.onPaymentConfirmed(done)` 호출.
     - `PaymentStatus.DONE`이 확정된 경우에만 미종료 기록(`ENTERED`/`PARKED`/`EXITING`/`NEEDS_CHECK`)을 `EXITED`로 자동 전환(스캔 세션 유무와 무관, `approvedAt`을 출차 시각으로 사용, 과거 주차면 이력 보존 및 타 차량 점유 면 보호).
5. `recoverProcessing(String, TossPaymentsClient.TossPayment)`:
   - `toss != null && toss.isDone()`으로 `DONE`이 확정된 경우에만 `refreshPaymentState(payment.getRecord())` 직후 `nagagiPaymentIntegrationService.onPaymentConfirmed(payment)` 호출.
6. `cancel(...)` / `recoverCanceling(...)`:
   - 변경 불필요. 기존 `refreshPaymentState(record)`는 `exitTime`이나 `status=EXITED`를 되돌리지 않으므로 결제 취소 시 자동 재입차되지 않음.

### 최소 diff (`PaymentService.java`)

```diff
--- a/src/main/java/com/example/chagok/payment/service/PaymentService.java
+++ b/src/main/java/com/example/chagok/payment/service/PaymentService.java
@@ -10,6 +10,7 @@ import com.example.chagok.member.model.entity.MemberEntity;
 import com.example.chagok.member.repository.MemberRepository;
 import com.example.chagok.notification.model.entity.NotificationType;
 import com.example.chagok.notification.service.NotificationService;
+import com.example.chagok.nagagi.service.NagagiPaymentIntegrationService;
 import com.example.chagok.payment.model.dto.FeeDto;
 import com.example.chagok.payment.model.dto.PaymentDto;
 import com.example.chagok.payment.model.dto.PaymentReadyDto;
@@ -47,6 +48,7 @@ public class PaymentService {
     private final TossPaymentsClient tossPaymentsClient;
     private final NotificationService notificationService; // 미정산 출차 관리자 알림
     private final TransactionTemplate transactionTemplate; // confirm을 단계별 트랜잭션으로 나누기 위해
+    private final NagagiPaymentIntegrationService nagagiPaymentIntegrationService;
 
     // 회원: 내 차량들의 진행 중 주차 기록 + 지금 요금
     @Transactional(readOnly = true)
@@ -91,7 +93,7 @@ public class PaymentService {
                 .record(record)
                 .member(member)
                 .amount(fee.getAmount())
-                .paidUntil(now)                                    // 이 시각까지의 요금
+                .paidUntil(fee.getCalculatedAt())                  // 스캔 스냅샷 또는 현재 계산 기준 시각
                 .status(PaymentStatus.READY)
                 .build());
         return PaymentReadyDto.from(payment, "member-" + member.getMemberId());
@@ -109,6 +111,10 @@ public class PaymentService {
             transactionTemplate.executeWithoutResult(status -> failIfReady(orderId, "결제 금액 불일치"));
             throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결제 금액이 맞지 않습니다.");
         }
+        // 스캔 스냅샷이 확정된 뒤 오래된 READY 주문이 충돌하면 금액을 임의 변경하지 않고 재조회/재준비를 요구
+        if (payment.getStatus() == PaymentStatus.READY) {
+            nagagiPaymentIntegrationService.validateReadyOrderAgainstSnapshot(payment);
+        }
 
         // 1단계: READY → PROCESSING (동시에 와도 1을 받는 요청 하나만 진행)
         Integer changed = transactionTemplate.execute(status -> paymentRepository.markProcessing(orderId, now()));
@@ -140,6 +146,7 @@ public class PaymentService {
             PaymentEntity done = paymentRepository.findByOrderId(orderId).orElseThrow();
             done.markDone(result.paymentKey(), result.approvedAt());
             refreshPaymentState(done.getRecord());
+            nagagiPaymentIntegrationService.onPaymentConfirmed(done);
             return PaymentDto.from(done);
         });
     }
@@ -191,10 +198,14 @@ public class PaymentService {
         if (toss != null && toss.isDone()) {
             payment.markDone(toss.paymentKey(), toss.approvedAt());
+            refreshPaymentState(payment.getRecord());
+            nagagiPaymentIntegrationService.onPaymentConfirmed(payment);
+            return;
         } else {
             payment.markFailed("승인 확인 안 됨 (복구 작업)");
         }
         refreshPaymentState(payment.getRecord());
     }
 
@@ -295,18 +306,7 @@ public class PaymentService {
     // 요금 계산: 지점 요금 규칙 + 이미 낸 금액을 빼고 낼 금액 계산
     private FeeDto quote(ParkingRecordEntity record, MemberEntity member, LocalDateTime now) {
-        // 지점 요금 규칙이 DB에 없으면 기본 요금으로 계산 (SQL을 안 넣어도 바로 정산 가능)
-        FeePolicyEntity policy = feePolicyRepository.findByBranch_BranchId(record.getBranch().getBranchId())
-                .orElseGet(() -> defaultPolicy(record.getBranch()));
-        int alreadyPaid = paymentRepository.sumDoneAmount(record.getRecordId());
-
-        // 결제 후 출차 유예 시간 안이면 결제한 시각 기준으로 계산 → 추가 요금 0원 (정산 완료)
-        // 유예 시간이 지나면 지금 기준으로 계산해서 그동안의 추가 요금만 받음
-        LocalDateTime calcAt = paymentRepository
-                .findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(record.getRecordId(), PaymentStatus.DONE)
-                .map(PaymentEntity::getPaidUntil)
-                .filter(paidUntil -> !now.isAfter(paidUntil.plusMinutes(policy.getExitGraceMinutes())))
-                .orElse(now);
-        return feeCalculator.calculate(record, member, policy, calcAt, alreadyPaid);
+        return nagagiPaymentIntegrationService.quoteForApp(record, member, now);
     }
```

> **참고**: `PaymentService` 테스트 중 `new PaymentService(...)` 또는 `@Import` 슬라이스 테스트가 있다면 `NagagiPaymentIntegrationService` 빈(또는 mock)을 함께 등록해야 합니다.

---

## 2. `SecurityConfig.java` 연결 패치

대상 파일: `src/main/java/com/example/chagok/config/SecurityConfig.java`

현재 `NagagiPersistenceService`가 모든 요청에서 `AccessChecker.findAdmin(loginUser)` 및 `checkAdminBranch`를 검증하므로 비관리자(`MEMBER`)는 이미 `403 FORBIDDEN`으로 차단됩니다. 필터 체인 단계에서도 명시적으로 `ADMIN` 역할을 제한하려면 아래 2줄을 추가합니다.

```diff
--- a/src/main/java/com/example/chagok/config/SecurityConfig.java
+++ b/src/main/java/com/example/chagok/config/SecurityConfig.java
@@ -152,6 +152,8 @@ public class SecurityConfig {
                         .requestMatchers("/api/admin/wook-exit/v1", "/api/admin/wook-exit/v1/**")
                         .hasRole("ADMIN")
+                        .requestMatchers("/api/admin/nagagi/v1", "/api/admin/nagagi/v1/**")
+                        .hasRole("ADMIN")
                         .requestMatchers("/api/event", "/api/event/**")
                         .hasRole("MEMBER")
```

---

## 3. DB 마이그레이션 및 선택 환경 설정

### SQL 마이그레이션
- 파일: `src/main/resources/sql/nagagi_migration.sql`
- PostgreSQL에 멱등 실행 가능합니다 (`CREATE TABLE IF NOT EXISTS`, `CREATE INDEX IF NOT EXISTS`).
- 기존 테이블(`parking_record`, `payment`, `vehicle`, `register`, `push_installation`, `parking_seat` 등)은 일절 변경하지 않습니다.

### 환경 설정 (모두 기본값 내장, 필요 시 `application.properties` 또는 `.env`에서 재정의)
```properties
# Python OCR 서버 주소 (기본값: ${app.plate-api.base-url})
app.nagagi.python-base-url=${PLATE_API_BASE_URL:http://127.0.0.1:8000}
app.nagagi.connect-timeout=PT3S
app.nagagi.read-timeout=PT30M
app.nagagi.max-line-bytes=1048576

# 업로드 영상 독립 보관 디렉터리 및 용량/보관 한도
app.nagagi.storage-dir=
app.nagagi.max-input-video-bytes=524288000
app.nagagi.max-storage-disk-bytes=2147483648
app.nagagi.media-retention=PT2H
app.nagagi.session-retention=PT24H
app.nagagi.in-memory-session-ttl=PT30M
app.nagagi.cleanup-interval=PT1M

# 동시 실행/구독/진행률 제어
app.nagagi.max-active-sessions=4
app.nagagi.max-in-memory-sessions=50
app.nagagi.max-events-per-session=10000
app.nagagi.max-seen-python-seqs=40000
app.nagagi.max-subscribers-per-session=8
app.nagagi.progress-throttle-ms=250
app.nagagi.push-worker-threads=2
```
