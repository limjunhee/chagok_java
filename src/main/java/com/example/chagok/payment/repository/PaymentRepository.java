package com.example.chagok.payment.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;

// JpaRepository<엔티티, PK 타입>
public interface PaymentRepository extends JpaRepository<PaymentEntity, Long> {

    // 주문번호로 한 건 (승인·실패 처리, 응답에 번호판을 쓰므로 기록·차량까지 한 번에)
    @Query("""
            select p from PaymentEntity p
            join fetch p.record r
            join fetch r.vehicle
            join fetch p.member
            where p.orderId = :orderId
            """)
    Optional<PaymentEntity> findByOrderId(@Param("orderId") String orderId);

    // 멱등 처리 핵심: READY일 때만 PROCESSING으로 바꿈
    // 바뀐 행 수가 1이면 이 요청이 승인을 진행, 0이면 이미 다른 요청이 처리 중이거나 끝남
    // (벌크 update는 updated_at 자동 갱신이 안 돼서 직접 넣음)
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update PaymentEntity p
            set p.status = com.example.chagok.payment.model.entity.PaymentStatus.PROCESSING,
                p.updatedAt = :now
            where p.orderId = :orderId
              and p.status = com.example.chagok.payment.model.entity.PaymentStatus.READY
            """)
    int markProcessing(@Param("orderId") String orderId, @Param("now") LocalDateTime now);

    // 환불 멱등 처리: DONE이고 취소 요청 중이 아닐 때만 취소 요청 시각을 기록 (동시에 두 번 눌러도 하나만 진행)
    // 상태값을 새로 만들지 않고 컬럼으로 표시: DB의 status 체크 제약을 바꾸지 않아도 됨
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update PaymentEntity p
            set p.cancelRequestedAt = :now,
                p.updatedAt = :now
            where p.orderId = :orderId
              and p.status = com.example.chagok.payment.model.entity.PaymentStatus.DONE
              and p.cancelRequestedAt is null
            """)
    int markCanceling(@Param("orderId") String orderId, @Param("now") LocalDateTime now);

    // 토스가 취소를 거절했거나 취소가 확인되지 않으면 취소 요청 표시를 지움 (결제 완료 그대로)
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update PaymentEntity p
            set p.cancelRequestedAt = null,
                p.updatedAt = :now
            where p.orderId = :orderId
              and p.status = com.example.chagok.payment.model.entity.PaymentStatus.DONE
            """)
    int revertCanceling(@Param("orderId") String orderId, @Param("now") LocalDateTime now);

    // 복구용: 취소 요청 후 응답을 못 받고 오래 멈춘 결제
    List<PaymentEntity> findByStatusAndCancelRequestedAtBefore(PaymentStatus status, LocalDateTime before);

    // 이 주차 기록의 가장 최근 완료 결제 (출차할 때 정산 여부·유예 시간 확인)
    Optional<PaymentEntity> findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(
            Long recordId, PaymentStatus status);

    // 이미 완료된 결제가 있는지 (결제 준비 때 중복 결제 막기)
    boolean existsByRecord_RecordIdAndStatus(Long recordId, PaymentStatus status);

    // 회원용: 내 결제 내역 (최근 순)
    @Query("""
            select p from PaymentEntity p
            join fetch p.record r
            join fetch r.vehicle
            where p.member.memberId = :memberId
            order by p.createdAt desc
            """)
    List<PaymentEntity> findMyPayments(@Param("memberId") Long memberId);

    // 관리자용: 한 지점의 기간 내 결제 내역 (status가 null이면 전체, 최근 순)
    @Query("""
            select p from PaymentEntity p
            join fetch p.record r
            join fetch r.vehicle
            where r.branch.branchId = :branchId
              and p.createdAt >= :start and p.createdAt < :end
              and (:status is null or p.status = :status)
            order by p.createdAt desc
            """)
    List<PaymentEntity> findBranchPayments(@Param("branchId") Long branchId,
            @Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
            @Param("status") PaymentStatus status);

    // 복구용: 오래 PROCESSING에 멈춘 결제 (승인 응답을 못 받은 경우 → 토스에 조회해서 맞춤)
    List<PaymentEntity> findByStatusAndUpdatedAtBefore(PaymentStatus status, LocalDateTime before);

        // 이 주차 기록에서 이미 결제 완료된 금액 합계 (추가 요금 계산용)
    @Query("""
            select coalesce(sum(p.amount), 0) from PaymentEntity p
            where p.record.recordId = :recordId
              and p.status = com.example.chagok.payment.model.entity.PaymentStatus.DONE
            """)
    int sumDoneAmount(@Param("recordId") Long recordId);

    // 결제창만 열고 끝난 READY를 FAILED로 정리 (새 결제 준비 직전에 바로 실행)
    @Modifying(flushAutomatically = true)
    @Query("""
            update PaymentEntity p
            set p.status = com.example.chagok.payment.model.entity.PaymentStatus.FAILED,
                p.failReason = '새 결제로 대체', p.updatedAt = :now
            where p.record.recordId = :recordId
              and p.status = com.example.chagok.payment.model.entity.PaymentStatus.READY
            """)
    int expireReady(@Param("recordId") Long recordId, @Param("now") LocalDateTime now);
}