package com.example.chagok.payment.scheduler;

import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.payment.service.PaymentService;
import com.example.chagok.payment.service.TossPaymentsClient;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneId;

// 토스 응답을 못 받아 PROCESSING(승인 중) · 취소 요청 중에 멈춘 결제를 토스 기록과 맞춥니다.
// 멈춘 채로 두면 같은 주차 기록으로 다시 결제할 수 없어서 주기적으로 정리합니다.
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentRecoveryScheduler {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PaymentRepository paymentRepository;
    private final PaymentService paymentService;
    private final TossPaymentsClient tossPaymentsClient;
    private final TransactionTemplate transactionTemplate;

    // 기본 5분마다, 마지막 변경 후 5분 넘게 멈춘 결제만
    @Scheduled(fixedDelayString = "${app.toss.recovery-delay-ms:300000}",
            initialDelayString = "${app.toss.recovery-delay-ms:300000}")
    public void recover() {
        LocalDateTime before = LocalDateTime.now(SEOUL).minusMinutes(5);

        for (PaymentEntity stuck : paymentRepository.findByStatusAndUpdatedAtBefore(PaymentStatus.PROCESSING, before)) {
            String orderId = stuck.getOrderId();
            try {
                TossPaymentsClient.TossPayment toss = tossPaymentsClient.findByOrderId(orderId); // 트랜잭션 밖
                transactionTemplate.executeWithoutResult(status -> paymentService.recoverProcessing(orderId, toss));
                log.info("결제 승인 복구 완료 orderId={}", orderId);
            } catch (RuntimeException e) {
                log.warn("결제 승인 복구 실패 orderId={} : {}", orderId, e.getMessage()); // 다음 주기에 다시 시도
            }
        }

        for (PaymentEntity stuck : paymentRepository.findByStatusAndCancelRequestedAtBefore(PaymentStatus.DONE, before)) {
            String orderId = stuck.getOrderId();
            try {
                TossPaymentsClient.TossPayment toss = tossPaymentsClient.findByOrderId(orderId);
                transactionTemplate.executeWithoutResult(status -> paymentService.recoverCanceling(orderId, toss));
                log.info("결제 취소 복구 완료 orderId={}", orderId);
            } catch (RuntimeException e) {
                log.warn("결제 취소 복구 실패 orderId={} : {}", orderId, e.getMessage());
            }
        }
    }
}
