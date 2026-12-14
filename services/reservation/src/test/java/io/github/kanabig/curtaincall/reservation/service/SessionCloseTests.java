package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

/** 닫힌 회차의 쓰기 거절, 진행 중인 일의 마무리, 닫기 완료(SessionSettled). */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.cleanup.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
class SessionCloseTests extends OrderIntegrationTest {

    @Autowired
    SeatInventoryService inventory;

    @Autowired
    SessionSettleService settle;

    @Autowired
    ReservationService reservationService;

    @Autowired
    HoldStatsRecorder statsRecorder;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void startFarAhead() {
        // 앞 테스트가 버퍼에 남긴 집계를 비운다
        statsRecorder.flush();
        jdbc.update("DELETE FROM user_hold_stats");
        jdbc.update(
                "UPDATE session_stock SET start_at = ? WHERE session_id = ?",
                Timestamp.from(Instant.now().plus(Duration.ofDays(30))),
                SESSION);
    }

    private void close(Long version) {
        tx.executeWithoutResult(status -> inventory.close(SESSION, null, version));
    }

    private String sessionStatus() {
        return jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = ?", String.class, SESSION);
    }

    private List<String> settled() {
        return jdbc.queryForList(
                "SELECT payload FROM outbox WHERE event_type = 'SessionSettled' AND message_key = ?",
                String.class,
                String.valueOf(SESSION));
    }

    private static void rejected(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.SESSION_NOT_ON_SALE));
    }

    @Test
    @DisplayName("닫힌 회차는 점유·주문 생성·결제 시작·예매 취소를 거절하고 아무것도 바꾸지 않는다")
    void rejectsNewWork() {
        String confirmed = orderInPayment(USER, 1L);
        approved(confirmed);
        String reservationId = jdbc.queryForObject(
                "SELECT reservation_id FROM reservation WHERE order_id = ?", String.class, confirmed);
        String held = hold(USER + 1, 2L).holdId();
        String pending = orderService
                .createOrder(USER + 2, SESSION, key(), hold(USER + 2, 3L).holdId())
                .orderId();

        close(1L);

        rejected(() -> hold(USER + 3, 4L));
        rejected(() -> hold(USER + 3, 1L));
        rejected(() -> orderService.createOrder(USER + 1, SESSION, key(), held));
        rejected(() -> orderService.startPayment(USER + 2, SESSION, pending, key(), "tok_approve"));
        rejected(() -> reservationService.cancel(USER, reservationId, key()));
        assertThat(status(pending)).isEqualTo("PENDING_PAYMENT");
        assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
                .isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("닫힌 회차에는 한도 행이 새로 생기지 않는다")
    void noQuotaRowAfterClose() {
        close(1L);

        rejected(() -> hold(USER, 1L));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_session_quota", Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("닫기 전에 시작한 결제는 승인·실패·좌석 소실 모두 끝까지 처리되고, 그 뒤에 SessionSettled가 한 번 나간다")
    void paymentsInProgressFinish() {
        String approvedOrder = orderInPayment(USER, 1L);
        String failedOrder = orderInPayment(USER + 1, 2L);
        String lostOrder = orderInPayment(USER + 2, 3L);
        close(7L);

        assertThat(settle.settleDue()).isZero();
        assertThat(sessionStatus()).isEqualTo("CLOSING");
        assertThat(settled()).isEmpty();

        approved(approvedOrder);
        deliver("PaymentFailed", failedOrder, Map.of("reason", "CARD_DECLINED"));
        jdbc.update("UPDATE seat_inventory SET hold_id = NULL, status = 'AVAILABLE' WHERE seat_id = 3");
        approved(lostOrder);
        assertThat(status(lostOrder)).isEqualTo("REFUNDING");
        assertThat(settle.settleDue()).isZero();
        deliver("PaymentCancelled", lostOrder, Map.of("reason", "SEAT_LOST"));

        assertThat(status(approvedOrder)).isEqualTo("CONFIRMED");
        assertThat(status(failedOrder)).isEqualTo("FAILED");
        assertThat(status(lostOrder)).isEqualTo("REFUNDED");
        assertThat(settle.settleDue()).isEqualTo(1);
        assertThat(sessionStatus()).isEqualTo("CLOSED");
        assertThat(settled()).singleElement().asString().containsPattern("\"closingVersion\": ?7\\b");

        // 같은 닫기를 다시 받아도 다시 내지 않는다
        close(7L);
        assertThat(settle.settleDue()).isZero();
        assertThat(sessionStatus()).isEqualTo("CLOSED");
        assertThat(settled()).hasSize(1);
    }

    @Test
    @DisplayName("점유와 미결제 주문은 해제·만료된 뒤에야 닫기가 끝난다")
    void waitsForHoldAndUnpaidOrder() {
        String released = hold(USER, 1L).holdId();
        String pending = orderService
                .createOrder(USER + 1, SESSION, key(), hold(USER + 1, 2L).holdId())
                .orderId();
        close(1L);

        holdService.release(released, USER);
        assertThat(settle.settleDue()).isZero();

        jdbc.update("UPDATE orders SET hold_expires_at = NOW(6) - INTERVAL 1 DAY WHERE order_id = ?", pending);
        jdbc.update("UPDATE seat_inventory SET expires_at = NOW(6) - INTERVAL 1 DAY WHERE seat_id = 2");
        assertThat(orderService.expireOverdue()).isEqualTo(1);
        assertThat(settle.settleDue()).isEqualTo(1);
    }

    @Test
    @DisplayName("버전 없는 닫기(판매 중지)는 알림 없이 CLOSED가 되고, 뒤에 버전이 있는 닫기가 오면 한 번 알린다")
    void suspendThenClosing() {
        close(null);
        assertThat(settle.settleDue()).isEqualTo(1);
        assertThat(settled()).isEmpty();

        close(3L);
        assertThat(settle.settleDue()).isEqualTo(1);
        close(null);
        close(2L);

        assertThat(sessionStatus()).isEqualTo("CLOSED");
        assertThat(settled()).hasSize(1);
    }

    @Test
    @DisplayName("재고를 만들기 전에 닫힌 회차는 재고가 만들어지면 CLOSING이 된다")
    void closedBeforeInventory() {
        tx.executeWithoutResult(status -> inventory.close(50L, null, 1L));
        assertThat(jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = 50", String.class))
                .isEqualTo("PENDING");
        org.mockito.Mockito.doReturn(seatMap(5)).when(eventClient).fetchSeatMap(50L);

        assertThat(inventory.processPending()).isEqualTo(1);

        assertThat(jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = 50", String.class))
                .isEqualTo("CLOSING");
        inventory.requireReady(50L);
        rejected(() -> holdService.hold(50L, USER, List.of(1L)));
    }

    @Test
    @DisplayName("닫힌 회차도 삭제 이벤트를 받으면 정리 대상이 된다")
    void closedSessionIsCleanedAfterDelete() {
        close(1L);
        settle.settleDue();

        inventory.markDeleted(SESSION);

        assertThat(sessionStatus()).isEqualTo("DELETING");
    }

    @Test
    @DisplayName("CLOSED 뒤에 도착한 점유 집계는 행을 만들지 않고 버린 수를 센다")
    void dropsStatsAfterClosed() {
        double before = meters.counter(MetricNames.HOLD_STATS_DROPPED).count();
        close(1L);
        settle.settleDue();
        statsRecorder.record(SESSION, USER, "conflict");

        statsRecorder.flush();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_hold_stats", Integer.class))
                .isZero();
        assertThat(meters.counter(MetricNames.HOLD_STATS_DROPPED).count() - before)
                .isEqualTo(1);
    }

    @Test
    @DisplayName("닫기 전에 모은 점유 집계는 완료 판정이 먼저 반영한다")
    void flushesStatsBeforeSettle() {
        holdService.release(hold(USER, 1L).holdId(), USER);
        close(1L);

        assertThat(settle.settleDue()).isEqualTo(1);

        assertThat(jdbc.queryForObject("SELECT successes FROM user_hold_stats", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("진행 중인 일이 기준 시간 넘게 끝나지 않으면 정체 지표에 센다")
    void countsStalledClosing() {
        orderInPayment(USER, 1L);
        close(1L);
        var gauge = meters.get(MetricNames.SESSION_CLOSING_STALLED).gauge();
        assertThat(gauge.value()).isZero();

        jdbc.update(
                "UPDATE session_stock SET closing_at = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(1))));

        assertThat(gauge.value()).isEqualTo(1);
    }
}
