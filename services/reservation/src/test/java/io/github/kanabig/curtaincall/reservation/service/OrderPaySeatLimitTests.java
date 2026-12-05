package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** RSV-11 결제 진행 좌석을 1인 한도에 포함한다. 점유 연장은 끄고(0s) 표시만으로 한도를 지키는지 본다. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false",
            "curtaincall.order.payment-hold-extension=0s",
            "curtaincall.order.min-hold-remaining=0s"
        })
class OrderPaySeatLimitTests extends OrderIntegrationTest {

    private void expireHold(String holdId, Instant at) {
        jdbc.update("UPDATE seat_inventory SET expires_at = ? WHERE hold_id = ?", Timestamp.from(at), holdId);
    }

    private String holdIdOf(String orderId) {
        return jdbc.queryForObject("SELECT hold_id FROM orders WHERE order_id = ?", String.class, orderId);
    }

    private int owned(long userId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM seat_inventory WHERE holder_id = ?"
                        + " AND (status = 'SOLD' OR (status = 'HELD' AND (expires_at >= NOW(6) OR pay_locked)))",
                Integer.class,
                userId);
    }

    @Test
    @DisplayName("[RSV-11] 결제 중 점유가 만료돼도 같은 사용자가 새로 잡으면 한도 초과이고, 승인되면 4매만 판매된다")
    void expiredPayingSeatsStillCount() {
        String orderId = orderInPayment(USER, 1L, 2L, 3L, 4L);
        expireHold(holdIdOf(orderId), Instant.now().minusSeconds(1));

        assertThatThrownBy(() -> hold(USER, 10L))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.PURCHASE_LIMIT_EXCEEDED));

        approved(orderId);
        assertThat(status(orderId)).isEqualTo("CONFIRMED");
        assertThat(seatsWithStatus("SOLD")).isEqualTo(4);
        assertThat(owned(USER)).isEqualTo(4);
    }

    @Test
    @DisplayName("[RSV-11] 결제를 시작하지 않은 점유는 만료되면 한도에서 빠진다")
    void unpaidExpiredNotCounted() {
        var held = hold(USER, 1L, 2L, 3L, 4L);
        expireHold(held.holdId(), Instant.now().minusSeconds(1));

        assertThat(hold(USER, 10L, 11L).seatIds()).hasSize(2);
    }

    @Test
    @DisplayName("[RSV-11] 결제 중 만료된 좌석을 다른 사용자가 가져가면 표시가 지워지고, 승인 뒤 확정되지 않고 환불된다")
    void takenSeatRefunded() {
        String orderId = orderInPayment(USER, 1L, 2L);
        expireHold(holdIdOf(orderId), Instant.now().minusSeconds(1));

        hold(USER + 1, 1L);

        assertThat(jdbc.queryForObject(
                        "SELECT pay_locked FROM seat_inventory WHERE session_id = ? AND seat_id = 1",
                        Boolean.class,
                        SESSION))
                .isFalse();
        approved(orderId);
        assertThat(status(orderId)).isEqualTo("REFUNDING");
        assertThat(seatsWithStatus("SOLD")).isZero();
        assertThat(outboxTypes(orderId)).contains("CancelPayment");
    }

    @Test
    @DisplayName("[RSV-11] 결제 실패·재전송 때 표시가 맞춰지고, 실패하면 좌석과 함께 표시도 풀린다")
    void markerFollowsOrderLifecycle() {
        String orderId = orderInPayment(USER, 1L, 2L);
        assertThat(sagaService.resendDue()).isZero();
        jdbc.update("UPDATE orders SET next_resend_at = ? WHERE order_id = ?", Timestamp.from(Instant.now()), orderId);
        assertThat(sagaService.resendDue()).isEqualTo(1);
        assertThat(payLockedCount()).isEqualTo(2);

        deliver("PaymentFailed", orderId, java.util.Map.of("reason", "DECLINED"));
        assertThat(payLockedCount()).isZero();
        assertThat(seatsWithStatus("AVAILABLE")).isEqualTo(20);
    }

    private int payLockedCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM seat_inventory WHERE pay_locked", Integer.class);
    }

    @RepeatedTest(20)
    @DisplayName("[RSV-11] 만료 직전 결제 시작과 같은 사용자의 새 점유가 동시에 와도 한도(4매)를 넘지 않는다")
    void concurrentPayStartAndNewHold() throws Exception {
        String orderId = orderService
                .createOrder(USER, SESSION, key(), hold(USER, 1L, 2L, 3L).holdId())
                .orderId();
        // 만료 직전: 결제 시작이 통과할 수도, 새 점유가 만료로 보고 먼저 갈 수도 있는 경계
        String holdId = holdIdOf(orderId);
        expireHold(holdId, Instant.now().plusMillis(30));

        List<Callable<Object>> tasks = new ArrayList<>();
        tasks.add(() -> orderService.startPayment(USER, SESSION, orderId, key(), "tok_approve"));
        tasks.add(() -> {
            Thread.sleep(25);
            return hold(USER, 10L, 11L);
        });
        runConcurrently(tasks);

        // 결제 중 표시가 됐다면 3 + 새 점유 2는 불가능하다. 표시가 안 됐다면 만료된 3매는 한도 밖이다
        assertThat(owned(USER)).isLessThanOrEqualTo(4);
    }
}
