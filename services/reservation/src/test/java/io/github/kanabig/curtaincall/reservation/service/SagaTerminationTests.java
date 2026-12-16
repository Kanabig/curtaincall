package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

/** RSV-6, RSV-9 결제 Saga의 종결: 응답 시한, 늦은 승인, 취소 명령 재전송과 거절, 회차 닫기. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
class SagaTerminationTests extends OrderIntegrationTest {

    @Autowired
    ReservationService reservationService;

    @Autowired
    SeatInventoryService inventory;

    @Autowired
    SessionSettleService settle;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void startFarAhead() {
        jdbc.update(
                "UPDATE session_stock SET start_at = ? WHERE session_id = ?",
                Timestamp.from(Instant.now().plus(Duration.ofDays(30))),
                SESSION);
    }

    @Test
    @DisplayName("결제 시작 뒤 15분 동안 응답이 없으면 FAILED(PAYMENT_TIMEOUT)로 끝내고 좌석을 풀며 CancelPayment를 보낸다")
    void givesUpAfterPaymentTimeout() throws Exception {
        String orderId = orderInPayment(USER, 1L, 2L);
        startedAgo(orderId, Duration.ofMinutes(15));

        assertThat(sagaService.resendDue()).isEqualTo(1);

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(orderService.get(USER, orderId).failureCode()).isEqualTo("PAYMENT_TIMEOUT");
        assertThat(seatsWithStatus("AVAILABLE")).isEqualTo(20);
        assertThat(outboxTypes(orderId)).containsExactly("ApprovePayment", "CancelPayment");
        var cancel = outboxPayload(orderId, "CancelPayment");
        assertThat(cancel.get("reason").asText()).isEqualTo("PAYMENT_TIMEOUT");
        assertThat(cancel.get("paymentId").isNull()).isTrue();
        makeDue(orderId);
        // 포기한 주문은 더 보내지 않는다
        assertThat(sagaService.resendDue()).isZero();
    }

    @Test
    @DisplayName("15분 전에는 계속 재전송하고 다음 재전송은 15분 시점을 넘기지 않는다")
    void resendNeverPassesDeadline() {
        String orderId = orderInPayment(USER, 1L);
        startedAgo(orderId, Duration.ofMinutes(14));
        Instant startedAt = jdbc.queryForObject(
                        "SELECT payment_started_at FROM orders WHERE order_id = ?", Timestamp.class, orderId)
                .toInstant();

        assertThat(sagaService.resendDue()).isEqualTo(1);

        assertThat(status(orderId)).isEqualTo("PAYMENT_REQUESTED");
        assertThat(nextResendAt(orderId)).isBeforeOrEqualTo(startedAt.plus(Duration.ofMinutes(15)));
    }

    @Test
    @DisplayName("FAILED·EXPIRED로 끝난 주문에 늦은 승인이 오면 상태는 두고 CancelPayment(PAYMENT_TIMEOUT)를 다시 보낸다")
    void lateApprovalIsRefunded() {
        String timedOut = orderInPayment(USER, 1L);
        startedAgo(timedOut, Duration.ofMinutes(15));
        sagaService.resendDue();
        String expired = orderService
                .createOrder(USER + 1, SESSION, key(), hold(USER + 1, 2L).holdId())
                .orderId();
        jdbc.update("UPDATE orders SET status = 'EXPIRED' WHERE order_id = ?", expired);

        approved(timedOut);
        approved(expired);

        assertThat(status(timedOut)).isEqualTo("FAILED");
        assertThat(status(expired)).isEqualTo("EXPIRED");
        assertThat(outboxTypes(timedOut)).containsExactly("ApprovePayment", "CancelPayment", "CancelPayment");
        assertThat(outboxTypes(expired)).containsExactly("CancelPayment");
    }

    @Test
    @DisplayName("환불 응답이 없는 REFUNDING 주문과 CANCEL_REQUESTED 예매는 2분 간격으로 CancelPayment를 다시 보낸다")
    void resendsCancel() throws Exception {
        String refunding = refunding(USER, 1L, 2L);
        String cancelling = cancelRequested(USER + 2, 3L);
        assertThat(sagaService.resendDue()).isZero();
        makeDue(refunding);
        makeDue(cancelling);

        assertThat(sagaService.resendDue()).isEqualTo(2);

        assertThat(outboxTypes(refunding)).containsExactly("ApprovePayment", "CancelPayment", "CancelPayment");
        assertThat(outboxTypes(cancelling))
                .containsExactly("ApprovePayment", "ReservationConfirmed", "CancelPayment", "CancelPayment");
        assertThat(jdbc.queryForList(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.reason')) FROM outbox"
                                + " WHERE event_type = 'CancelPayment' AND message_key = ?",
                        String.class,
                        cancelling))
                .containsExactly("USER_CANCEL", "USER_CANCEL");
        assertThat(nextResendAt(refunding)).isAfter(Instant.now().plusSeconds(100));

        deliver("PaymentCancelled", refunding, Map.of());
        deliver("PaymentCancelled", cancelling, Map.of());
        makeDue(refunding);
        makeDue(cancelling);
        assertThat(sagaService.resendDue()).isZero();
    }

    @Test
    @DisplayName("PaymentCancelRejected를 받으면 REFUNDING은 REFUND_FAILED, CANCEL_REQUESTED 예매는 CONFIRMED로 돌아간다")
    void cancelRejected() {
        String refunding = refunding(USER, 1L, 2L);
        String cancelling = cancelRequested(USER + 2, 3L);
        double before = meters.counter("order.refund.rejected").count();

        deliver("PaymentCancelRejected", refunding, Map.of("reason", "PAYMENT_NOT_FOUND"));
        deliver("PaymentCancelRejected", cancelling, Map.of("reason", "PAYMENT_NOT_FOUND"));

        assertThat(status(refunding)).isEqualTo("REFUND_FAILED");
        assertThat(orderService.get(USER, refunding).paymentStatus()).isEqualTo("APPROVED");
        assertThat(status(cancelling)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE order_id = ?", String.class, cancelling))
                .isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT status FROM seat_inventory WHERE seat_id = 3", String.class))
                .isEqualTo("SOLD");
        assertThat(meters.counter("order.refund.rejected").count()).isEqualTo(before + 2);
        makeDue(refunding);
        makeDue(cancelling);
        assertThat(sagaService.resendDue()).isZero();
    }

    @Test
    @DisplayName("닫힌 회차에서도 포기·재전송·거절이 처리되고 그 뒤 회차가 CLOSED가 된다")
    void closedSessionSettles() {
        String timedOut = orderInPayment(USER, 1L);
        String refunding = refunding(USER + 2, 2L, 3L);
        String cancelling = cancelRequested(USER + 4, 4L);
        tx.executeWithoutResult(status -> inventory.close(SESSION, null, 1L));
        assertThat(settle.settleDue()).isZero();

        startedAgo(timedOut, Duration.ofMinutes(15));
        makeDue(refunding);
        makeDue(cancelling);
        assertThat(sagaService.resendDue()).isEqualTo(3);
        assertThat(settle.settleDue()).isZero();
        deliver("PaymentCancelRejected", refunding, Map.of("reason", "PAYMENT_NOT_FOUND"));
        deliver("PaymentCancelled", cancelling, Map.of());

        assertThat(settle.settleDue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = ?", String.class, SESSION))
                .isEqualTo("CLOSED");
    }

    /** 좌석 하나를 잃게 만들어 SEAT_LOST 환불 중인 주문을 만든다. 마지막 좌석을 남의 점유로 넘긴다. */
    private String refunding(long userId, Long... seatIds) {
        String orderId = orderInPayment(userId, seatIds);
        jdbc.update(
                "UPDATE seat_inventory SET hold_id = ?, holder_id = ?, expires_at = ? WHERE seat_id = ?",
                UUID.randomUUID().toString(),
                userId + 1,
                Timestamp.from(Instant.now().minusSeconds(1)),
                seatIds[seatIds.length - 1]);
        approved(orderId);
        return orderId;
    }

    private String cancelRequested(long userId, Long... seatIds) {
        String orderId = orderInPayment(userId, seatIds);
        approved(orderId);
        String reservationId =
                jdbc.queryForObject("SELECT reservation_id FROM reservation WHERE order_id = ?", String.class, orderId);
        reservationService.cancel(userId, reservationId, key());
        return orderId;
    }

    /** 결제 시작이 {@code ago} 전이었던 것으로 돌리고 재전송 시각이 지나게 한다. */
    private void startedAgo(String orderId, Duration ago) {
        jdbc.update(
                "UPDATE orders SET payment_started_at = ? WHERE order_id = ?",
                Timestamp.from(Instant.now().minus(ago)),
                orderId);
        makeDue(orderId);
    }

    private void makeDue(String orderId) {
        jdbc.update(
                "UPDATE orders SET next_resend_at = ? WHERE order_id = ? AND next_resend_at IS NOT NULL",
                Timestamp.from(Instant.now().minusSeconds(1)),
                orderId);
    }

    private Instant nextResendAt(String orderId) {
        return jdbc.queryForObject("SELECT next_resend_at FROM orders WHERE order_id = ?", Timestamp.class, orderId)
                .toInstant();
    }
}
