package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.github.kanabig.curtaincall.reservation.repository.SeatHoldRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** RSV-11 결제 진행 좌석을 1인 한도에 포함한다. 점유 연장은 끄고(0s) 표시만으로 한도를 지키는지 본다. */
abstract class AbstractOrderPaySeatLimitTests extends OrderIntegrationTest {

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

    @Autowired
    SeatHoldService holdService;

    @Test
    @DisplayName("[RSV-2] 결제가 진행 중인 점유는 만료됐어도 해제를 거절하고, 승인되면 확정된다")
    void payingHoldCannotBeReleased() {
        String orderId = orderInPayment(USER, 1L, 2L);
        String holdId = holdIdOf(orderId);
        expireHold(holdId, Instant.now().minusSeconds(1));

        assertThatThrownBy(() -> holdService.release(holdId, USER))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.HOLD_PAYMENT_IN_PROGRESS));
        assertThatThrownBy(() -> holdService.release(holdId, USER + 1))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.HOLD_NOT_FOUND));

        approved(orderId);
        assertThat(status(orderId)).isEqualTo("CONFIRMED");
        assertThat(seatsWithStatus("SOLD")).isEqualTo(2);
    }

    @Test
    @DisplayName("[RSV-2] 결제 시작과 해제가 겹치면 하나만 성공하고, 결제가 시작됐으면 확정된다")
    void releaseRacingPayment() throws Exception {
        for (long seat = 1; seat <= 10; seat++) {
            String holdId = hold(USER + seat, seat).holdId();
            String orderId = orderService
                    .createOrder(USER + seat, SESSION, key(), holdId)
                    .orderId();
            long user = USER + seat;
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
                Future<Boolean> paid = executor.submit(() -> {
                    start.await();
                    return succeeds(() -> orderService.startPayment(user, SESSION, orderId, key(), "tok-ok"));
                });
                Future<Boolean> released = executor.submit(() -> {
                    start.await();
                    return succeeds(() -> holdService.release(holdId, user));
                });
                start.countDown();

                assertThat(paid.get()).isNotEqualTo(released.get());
                if (paid.get()) {
                    approved(orderId);
                    assertThat(status(orderId)).isEqualTo("CONFIRMED");
                }
            }
        }
    }

    private static boolean succeeds(Runnable action) {
        try {
            action.run();
            return true;
        } catch (BusinessException e) {
            return false;
        }
    }

    private int payLockedCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM seat_inventory WHERE pay_locked", Integer.class);
    }

    @Autowired
    SeatHoldRepository holdRepository;

    @Autowired
    TransactionTemplate tx;

    @Test
    @DisplayName("[RSV-11] 한도 행 잠금을 기다리는 사이 점유가 만료돼도 결제 시작은 잠근 뒤의 시각으로 판단한다(한도 4매)")
    void payStartReadsClockAfterQuotaLock() throws Exception {
        String orderId = orderService
                .createOrder(USER, SESSION, key(), hold(USER, 1L, 2L, 3L).holdId())
                .orderId();
        expireHold(holdIdOf(orderId), Instant.now().plusMillis(1500));

        CountDownLatch locked = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 새 점유: 한도 행을 잡고 있다가 만료 시각이 지난 뒤에 보유 수를 세고 잡는다(점유 전략과 같은 순서)
            Future<Object> newHold = pool.submit(() -> tx.execute(status -> {
                holdRepository.lockQuotaRow(USER, SESSION);
                locked.countDown();
                sleep(2200);
                Instant now = Instant.now();
                if (holdRepository.countOwned(SESSION, USER, now) + 2 > 4) {
                    return "LIMIT";
                }
                holdRepository.holdSeats(
                        SESSION, USER, UUID.randomUUID().toString(), List.of(10L, 11L), now, now.plusSeconds(300));
                return "HELD";
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            // 결제 시작은 한도 행에서 기다린다. 잠금을 얻는 시점에는 만료 시각이 지나 있다
            Future<Object> pay =
                    pool.submit(() -> orderService.startPayment(USER, SESSION, orderId, key(), "tok_approve"));
            assertThat(newHold.get(20, TimeUnit.SECONDS)).isEqualTo("HELD");
            try {
                pay.get(20, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                assertThat(e.getCause()).isInstanceOf(BusinessException.class);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(owned(USER)).isLessThanOrEqualTo(4);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
