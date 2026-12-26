# 관리자 "나가기" 기존 Spring 흐름 최소 연결 패치 (미적용)

이 문서는 기존 파일을 직접 수정하지 않는 원칙에 따라, 신규 패키지 `com.example.chagok.nagagi`를 기존 결제(`PaymentService`) 및 보안(`SecurityConfig`) 흐름에 연결하기 위한 **최소 diff**를 정리합니다.

> **주의**: 아래 패치는 실제 파일에 **아직 적용되지 않았습니다.**
> - 요금은 별도 스냅샷 테이블 없이 기존 `FeeCalculator` 규칙으로 **실시간 계산**합니다.
> - 패치 적용 전까지는 관리자 "나가기" API(`/api/admin/nagagi/v1/**`), OCR 스트리밍, 실시간 요금 계산, FCM 정산 요청(`push_send_log`), 관리자 최종 출차가 단독 동작합니다.
> - 기존 앱 결제 승인(`/post_paymentConfirm`) 및 결제 복구(`recoverProcessing`) 시 자동 출차는 아래 패치 적용 후 연결됩니다.

---

## 1. `PaymentService.java` 연결 패치

대상 파일: `src/main/java/com/example/chagok/payment/service/PaymentService.java`

### 변경 요약
1. `NagagiPaymentIntegrationService` 의존성 추가 (생성자 주입).
2. `confirm(LoginUser, String, String, Integer)`:
   - 3단계 `DONE` 저장 트랜잭션 안에서 `refreshPaymentState(done.getRecord())` 직후 `nagagiPaymentIntegrationService.onPaymentConfirmed(done)` 호출.
   - `PaymentStatus.DONE`이 확정된 경우에만 미종료 기록(`ENTERED`/`PARKED`/`EXITING`/`NEEDS_CHECK`)을 `EXITED`로 자동 전환 (`approvedAt`을 출차 시각으로 사용, 과거 주차면 이력 보존 및 타 차량 점유 면 보호).
3. `recoverProcessing(String, TossPaymentsClient.TossPayment)`:
   - `toss != null && toss.isDone()`으로 `DONE`이 확정된 경우에만 `refreshPaymentState(payment.getRecord())` 직후 `nagagiPaymentIntegrationService.onPaymentConfirmed(payment)` 호출.
4. `quote(...)` / `ready(...)` / `cancel(...)`:
   - 실시간 요금 계산을 그대로 사용하므로 변경 불필요.
   - `cancel(...)` 시 기존 `refreshPaymentState(record)`는 `exitTime`이나 `status=EXITED`를 되돌리지 않음.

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
 
@@ -140,6 +142,7 @@ public class PaymentService {
             PaymentEntity done = paymentRepository.findByOrderId(orderId).orElseThrow();
             done.markDone(result.paymentKey(), result.approvedAt());
             refreshPaymentState(done.getRecord());
+            nagagiPaymentIntegrationService.onPaymentConfirmed(done);
             return PaymentDto.from(done);
         });
     }
@@ -191,10 +194,14 @@ public class PaymentService {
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
```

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

## 3. DB 테이블 안내

- 별도의 `nagagi_*` 테이블은 사용하지 않습니다.
- 공용 FCM 발송 로그(`push_send_log`)와 구역 레이아웃(`parking_zone_layout`)은 `src/main/resources/sql/chagok_extra_tables.sql`에서 관리합니다.
