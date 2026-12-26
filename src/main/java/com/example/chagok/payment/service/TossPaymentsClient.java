package com.example.chagok.payment.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Map;

// 토스페이먼츠 결제 승인 API 호출 (시크릿 키는 .env → application.properties)
@Component
public class TossPaymentsClient {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final RestClient restClient;
    private final String confirmUrl;
    private final String apiUrl;      // 결제 조회·취소 기본 주소
    private final boolean mock;       // 모의 결제 (app.toss.mock)
    private final boolean keyMissing; // .env에 TOSS_SECRET_KEY가 없으면 결제 승인만 막고 서버는 정상 실행

    public TossPaymentsClient(@Value("${app.toss.secret-key}") String secretKey,
            @Value("${app.toss.confirm-url:https://api.tosspayments.com/v1/payments/confirm}") String confirmUrl,
            @Value("${app.toss.api-url:https://api.tosspayments.com/v1/payments}") String apiUrl,
            @Value("${app.toss.mock:false}") boolean mock) {
        // 인증: "시크릿키:" 를 Base64로 인코딩한 Basic 인증 (콜론 뒤 비밀번호는 비움)
        String auth = Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8));

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);   // 연결 3초
        factory.setReadTimeout(30_000);     // 응답 30초 (승인은 시간이 걸릴 수 있음)

        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Basic " + auth)
                .build();
        this.confirmUrl = confirmUrl;
        this.apiUrl = apiUrl;
        this.mock = mock;
        this.keyMissing = secretKey == null || secretKey.isBlank();
    }

    // 결제 승인: 성공하면 결과, 토스가 거절하면 TossPaymentException
    // 네트워크 오류·타임아웃은 RestClientException 그대로 (서비스에서 PROCESSING으로 둠)
    public ConfirmResult confirm(String paymentKey, String orderId, int amount) {
        if (mock) {
            // 모의 결제: 토스 호출 없이 바로 승인 성공 (금액 확인·멱등 처리는 PaymentService에서 그대로)
            String key = (paymentKey == null || paymentKey.isBlank()) ? "MOCK-" + orderId : paymentKey;
            return new ConfirmResult(key, LocalDateTime.now(SEOUL));
        }
        if (keyMissing) {
            throw new TossPaymentException("NO_SECRET_KEY", "토스 시크릿 키가 설정되지 않았습니다 (.env의 TOSS_SECRET_KEY)");
        }
        return restClient.post()
                .uri(confirmUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", orderId)   // 같은 주문을 다시 보내도 토스에서 한 번만 처리 (멱등키)
                .body(new ConfirmBody(paymentKey, orderId, amount))
                .exchange((request, response) -> {
                    if (response.getStatusCode().is2xxSuccessful()) {
                        TossResponse body = response.bodyTo(TossResponse.class);
                        return new ConfirmResult(body.paymentKey(), toSeoul(body.approvedAt()));
                    }
                    if (response.getStatusCode().is4xxClientError()) {
                        TossError error = response.bodyTo(TossError.class);
                        throw new TossPaymentException(
                                error != null ? error.code() : "UNKNOWN",
                                error != null ? error.message() : "결제 승인 거절");
                    }
                    // 5xx: 토스 쪽 문제 → 승인됐는지 알 수 없으므로 네트워크 오류처럼 처리
                    throw new IllegalStateException("토스 서버 오류: " + response.getStatusCode());
                });
    }

    // 결제 취소(전액 환불): 성공하면 취소 시각, 토스가 거절하면 TossPaymentException
    // 네트워크 오류·타임아웃은 그대로 던짐 (서비스에서 취소 요청 표시를 두고 복구 작업이 맞춤)
    public LocalDateTime cancel(String paymentKey, String orderId, String reason) {
        if (mock) {
            return LocalDateTime.now(SEOUL); // 모의 결제: 토스 호출 없이 바로 취소 성공
        }
        if (keyMissing) {
            throw new TossPaymentException("NO_SECRET_KEY", "토스 시크릿 키가 설정되지 않았습니다 (.env의 TOSS_SECRET_KEY)");
        }
        return restClient.post()
                .uri(apiUrl + "/{paymentKey}/cancel", paymentKey)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "cancel-" + orderId) // 승인과 다른 멱등키
                .body(Map.of("cancelReason", reason))
                .exchange((request, response) -> {
                    if (response.getStatusCode().is2xxSuccessful()) {
                        return LocalDateTime.now(SEOUL);
                    }
                    if (response.getStatusCode().is4xxClientError()) {
                        TossError error = response.bodyTo(TossError.class);
                        throw new TossPaymentException(
                                error != null ? error.code() : "UNKNOWN",
                                error != null ? error.message() : "결제 취소 거절");
                    }
                    throw new IllegalStateException("토스 서버 오류: " + response.getStatusCode());
                });
    }

    // 주문번호로 토스 결제 상태 조회 (복구 작업용). 토스에 없는 주문이면 null
    public TossPayment findByOrderId(String orderId) {
        if (mock || keyMissing) {
            return null; // 모의 결제: 토스 기록이 없음
        }
        return restClient.get()
                .uri(apiUrl + "/orders/{orderId}", orderId)
                .exchange((request, response) -> {
                    if (response.getStatusCode().value() == 404) {
                        return null;
                    }
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new IllegalStateException("토스 결제 조회 실패: " + response.getStatusCode());
                    }
                    TossResponse body = response.bodyTo(TossResponse.class);
                    return new TossPayment(body.paymentKey(), body.status(), toSeoul(body.approvedAt()));
                });
    }

    // "2026-12-15T16:05:00+09:00" → 서울 시간 LocalDateTime
    private LocalDateTime toSeoul(String approvedAt) {
        if (approvedAt == null) {
            return LocalDateTime.now(SEOUL);
        }
        return OffsetDateTime.parse(approvedAt).atZoneSameInstant(SEOUL).toLocalDateTime();
    }

    // 승인 요청 본문
    record ConfirmBody(String paymentKey, String orderId, int amount) {
    }

    // 승인 응답에서 쓰는 값만 (나머지 필드는 무시)
    record TossResponse(String paymentKey, String orderId, String status, String approvedAt, Integer totalAmount) {
    }

    // 토스 오류 응답 {"code": "...", "message": "..."}
    record TossError(String code, String message) {
    }

    // 토스에 저장된 결제 상태 (DONE, CANCELED, ABORTED, EXPIRED 등)
    public record TossPayment(String paymentKey, String status, LocalDateTime approvedAt) {
        public boolean isDone() {
            return "DONE".equals(status);
        }

        public boolean isCanceled() {
            return "CANCELED".equals(status) || "PARTIAL_CANCELED".equals(status);
        }
    }

    // 서비스에 돌려주는 승인 결과
    public record ConfirmResult(String paymentKey, LocalDateTime approvedAt) {
    }

    // 토스가 결제를 거절함 (돈이 빠지지 않은 경우)
    public static class TossPaymentException extends RuntimeException {
        private final String code;

        public TossPaymentException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }
}