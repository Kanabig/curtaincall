package io.github.kanabig.curtaincall.payment.repository;

import io.github.kanabig.curtaincall.payment.entity.Payment;
import io.github.kanabig.curtaincall.payment.entity.PaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, String> {

    Optional<Payment> findByOrderId(String orderId);

    /**
     * 잠글 결제의 ID만 읽는다. 엔티티를 먼저 읽어 두면 뒤의 잠금 읽기가 영속성 컨텍스트의 옛 값을 돌려주어, 그사이 커밋된 승인을 덮어쓴다.
     */
    @Query("select p.paymentId from Payment p where p.orderId = :orderId")
    Optional<String> findPaymentIdByOrderId(@Param("orderId") String orderId);

    /** 종결 상태이고 {@code before} 전에 마지막으로 바뀐 결제를 최대 {@code limit}건 지운다. 환불·거래 조회 대상 상태는 건드리지 않는다. */
    @Modifying
    @Query(value = """
                    DELETE FROM payment
                    WHERE status IN ('APPROVED', 'FAILED', 'CANCELLED') AND updated_at < :before
                    LIMIT :limit
                    """, nativeQuery = true)
    int deleteTerminalBefore(@Param("before") Instant before, @Param("limit") int limit);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.paymentId = :paymentId")
    Optional<Payment> findForUpdate(@Param("paymentId") String paymentId);

    /** 조회 시각이 된 UNKNOWN. 다른 인스턴스가 잡은 행은 건너뛴다(SKIP LOCKED). */
    @Query(value = """
                    SELECT * FROM payment
                    WHERE status = 'UNKNOWN' AND next_inquiry_at IS NOT NULL AND next_inquiry_at <= :now
                    ORDER BY next_inquiry_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                    """, nativeQuery = true)
    List<Payment> claimDueInquiries(@Param("now") Instant now, @Param("limit") int limit);

    /** 승인 호출 도중 멈춘 것으로 보이는 REQUESTED. */
    @Query(value = """
                    SELECT * FROM payment
                    WHERE status = 'REQUESTED' AND created_at <= :before
                    ORDER BY created_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                    """, nativeQuery = true)
    List<Payment> claimStaleRequests(@Param("before") Instant before, @Param("limit") int limit);

    /** 취소 시각이 된 CANCELLING·CANCEL_FAILED. 다른 인스턴스가 잡은 행은 건너뛴다(SKIP LOCKED). */
    @Query(value = """
                    SELECT * FROM payment
                    WHERE status IN ('CANCELLING', 'CANCEL_FAILED') AND next_cancel_at IS NOT NULL AND next_cancel_at <= :now
                    ORDER BY next_cancel_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                    """, nativeQuery = true)
    List<Payment> claimDueCancels(@Param("now") Instant now, @Param("limit") int limit);

    long countByStatus(PaymentStatus status);
}
