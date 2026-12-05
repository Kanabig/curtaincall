package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.github.kanabig.curtaincall.reservation.dto.ResultRecordsResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** [RSV-12] 결과용 서버 기록: 주문 상태 이력과 사용자별 점유 시도 집계. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
class ResultRecordTests extends OrderIntegrationTest {

    @Autowired
    ResultRecordService records;

    @Autowired
    HoldStatsRecorder statsRecorder;

    private List<String> historyOf(String orderId) {
        return jdbc.queryForList(
                "SELECT status FROM order_status_history WHERE order_id = ? ORDER BY id", String.class, orderId);
    }

    @Test
    @DisplayName("[RSV-12] 주문이 전이할 때마다 시각과 함께 이력이 남는다: 생성, 결제 요청, 확정")
    void confirmedOrderHistory() {
        Instant before = Instant.now().minusSeconds(1);
        String orderId = orderInPayment(USER, 1L);
        approved(orderId);

        assertThat(historyOf(orderId)).containsExactly("PENDING_PAYMENT", "PAYMENT_REQUESTED", "CONFIRMED");
        ResultRecordsResponse response = records.get(SESSION);
        var order = response.orders().get(0);
        assertThat(order.userId()).isEqualTo(USER);
        assertThat(order.history())
                .extracting(t -> t.status())
                .containsExactly("PENDING_PAYMENT", "PAYMENT_REQUESTED", "CONFIRMED");
        assertThat(order.history()).allSatisfy(t -> assertThat(t.at()).isAfter(before));
    }

    @Test
    @DisplayName("[RSV-12] 결제 실패와 좌석 소실 환불, 만료도 이력에 남는다")
    void failureRefundAndExpiryHistory() {
        String failed = orderInPayment(USER, 1L);
        deliver("PaymentFailed", failed, Map.of("reason", "CARD_DECLINED"));
        assertThat(historyOf(failed)).containsExactly("PENDING_PAYMENT", "PAYMENT_REQUESTED", "FAILED");

        String refunded = orderInPayment(USER + 1, 2L);
        jdbc.update(
                "UPDATE seat_inventory SET hold_id = ?, holder_id = ? WHERE seat_id = 2",
                java.util.UUID.randomUUID().toString(),
                USER + 9);
        approved(refunded);
        deliver("PaymentCancelled", refunded, Map.of("reason", "SEAT_LOST"));
        assertThat(historyOf(refunded))
                .containsExactly("PENDING_PAYMENT", "PAYMENT_REQUESTED", "REFUNDING", "REFUNDED");

        String pending = orderService
                .createOrder(USER + 2, SESSION, key(), hold(USER + 2, 3L).holdId())
                .orderId();
        jdbc.update(
                "UPDATE orders SET hold_expires_at = ? WHERE order_id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)),
                pending);
        assertThat(orderService.expireOverdue()).isEqualTo(1);
        assertThat(historyOf(pending)).containsExactly("PENDING_PAYMENT", "EXPIRED");
    }

    @Test
    @DisplayName("[RSV-12] 사용자별 점유 시도·성공·충돌·한도 초과 수와 첫 시각이 조회된다")
    void holdStatsPerUser() {
        hold(USER, 1L);
        assertThatThrownBy(() -> hold(USER + 1, 1L)).isNotNull();
        assertThatThrownBy(() -> hold(USER + 1, 1L)).isNotNull();
        hold(USER + 1, 2L);
        assertThatThrownBy(() -> hold(USER, 3L, 4L, 5L, 6L)).isNotNull();

        var holds = records.get(SESSION).holds();

        assertThat(holds).hasSize(2);
        var first = holds.get(0);
        assertThat(first.userId()).isEqualTo(USER);
        assertThat(first.attempts()).isEqualTo(2);
        assertThat(first.successes()).isEqualTo(1);
        assertThat(first.conflicts()).isZero();
        assertThat(first.limitExceeded()).isEqualTo(1);
        assertThat(first.firstSuccessAt()).isNotNull();
        var second = holds.get(1);
        assertThat(second.attempts()).isEqualTo(3);
        assertThat(second.successes()).isEqualTo(1);
        assertThat(second.conflicts()).isEqualTo(2);
    }

    @Test
    @DisplayName("[RSV-12] 집계는 여러 번 반영해도 더해지고, 처음 시각은 앞선 값을 유지한다")
    void flushesAccumulate() {
        hold(USER, 1L);
        statsRecorder.flush();
        Instant firstAttempt = records.get(SESSION).holds().get(0).firstAttemptAt();
        hold(USER, 2L);
        statsRecorder.flush();

        var stats = records.get(SESSION).holds().get(0);
        assertThat(stats.attempts()).isEqualTo(2);
        assertThat(stats.successes()).isEqualTo(2);
        assertThat(stats.firstAttemptAt()).isEqualTo(firstAttempt);
    }

    @Test
    @DisplayName("[RSV-12] 점유 요청은 집계 때문에 DB 쓰기를 늘리지 않는다(반영 전에는 집계 테이블이 비어 있다)")
    void holdPathDoesNotWriteStats() {
        statsRecorder.flush();
        hold(USER, 1L);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_hold_stats", Integer.class))
                .isZero();
    }
}
