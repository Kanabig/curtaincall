package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doReturn;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import io.github.kanabig.curtaincall.reservation.InventoryIntegrationTest;
import io.github.kanabig.curtaincall.reservation.entity.OrderStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

/** [RND-8] 삭제된 회차의 정리. 스케줄러는 끄고 직접 호출한다. settle 기본값이 0이라 삭제 이벤트 직후 정리 대상이 된다. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.cleanup.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false",
            "curtaincall.cleanup.chunk-size=7",
            "curtaincall.cleanup.postpone-warn-threshold=2",
            "curtaincall.cleanup.chunk-pause=1ms"
        })
class SessionCleanupTests extends InventoryIntegrationTest {

    @Autowired
    SeatInventoryService inventory;

    @Autowired
    SessionCleanupService cleanup;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    MeterRegistry meters;

    private void readySession(long sessionId, int seats) {
        doReturn(seatMap(seats)).when(eventClient).fetchSeatMap(sessionId);
        tx.executeWithoutResult(status -> inventory.requestInventory(sessionId));
        inventory.processPending();
    }

    private void insertOrder(String orderId, long sessionId, long userId, OrderStatus status) {
        jdbc.update(
                "INSERT INTO orders (order_id, hold_id, user_id, session_id, seat_ids, amount, status, hold_expires_at)"
                        + " VALUES (?, ?, ?, ?, '[1]', 10000, ?, ?)",
                orderId,
                UUID.randomUUID().toString(),
                userId,
                sessionId,
                status.name(),
                Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)));
        jdbc.update(
                "INSERT INTO order_status_history (order_id, user_id, session_id, status, occurred_at)"
                        + " VALUES (?, ?, ?, ?, NOW(6))",
                orderId,
                userId,
                sessionId,
                status.name());
        jdbc.update("INSERT INTO user_session_quota (user_id, session_id) VALUES (?, ?)", userId, sessionId);
        jdbc.update(
                "INSERT INTO user_hold_stats (session_id, user_id, first_attempt_at) VALUES (?, ?, NOW(6))",
                sessionId,
                userId);
    }

    private int count(String table, long sessionId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE session_id = ?", Integer.class, sessionId);
    }

    @Test
    @DisplayName("모든 주문이 최종 상태면 재고·주문·이력·통계를 지우고 DELETED 마커만 남긴다. 다른 회차는 그대로다")
    void cleansTerminalSession() {
        readySession(1L, 50);
        readySession(2L, 20);
        insertOrder("o-1", 1L, 11L, OrderStatus.CONFIRMED);
        insertOrder("o-2", 1L, 12L, OrderStatus.EXPIRED);
        insertOrder("o-3", 2L, 13L, OrderStatus.CONFIRMED);

        inventory.markDeleted(1L);

        assertThat(cleanup.cleanDue()).isEqualTo(1);
        for (String table : new String[] {
            "seat_inventory", "orders", "order_status_history", "user_hold_stats", "user_session_quota"
        }) {
            assertThat(count(table, 1L)).as(table).isZero();
            assertThat(count(table, 2L)).as(table + " (다른 회차)").isPositive();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = 1", String.class))
                .isEqualTo("DELETED");
        assertThat(cleanup.cleanDue()).isZero();
    }

    @Test
    @DisplayName("진행 중인 주문이 있으면 지우지 않고 미룬다. 주문이 끝나면 다음 주기에 지운다")
    void postponesWhileOrderInFlight() {
        readySession(3L, 20);
        insertOrder("o-4", 3L, 21L, OrderStatus.PAYMENT_REQUESTED);
        inventory.markDeleted(3L);

        assertThat(cleanup.cleanDue()).isZero();
        assertThat(inventoryCount(3L)).isEqualTo(20);
        assertThat(count("orders", 3L)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = 3", String.class))
                .isEqualTo("DELETING");

        jdbc.update("UPDATE orders SET status = 'CONFIRMED' WHERE order_id = 'o-4'");
        jdbc.update("UPDATE session_stock SET next_attempt_at = NOW(6) WHERE session_id = 3");

        assertThat(cleanup.cleanDue()).isEqualTo(1);
        assertThat(count("orders", 3L)).isZero();
        assertThat(inventoryCount(3L)).isZero();
    }

    @Test
    @DisplayName("진행 중인 일이 남아 있으면 매번 경고와 위반 지표를 남기고, 기준 횟수를 넘으면 정체 지표에 잡힌다")
    void countsStuckSessions() {
        readySession(30L, 10);
        insertOrder("o-30", 30L, 301L, OrderStatus.REFUNDING);
        inventory.markDeleted(30L);
        Gauge stuck = meters.get(MetricNames.CLEANUP_STUCK_SESSIONS).gauge();
        Counter violations =
                meters.get(MetricNames.CLEANUP_INVARIANT_VIOLATIONS).counter();
        double before = violations.count();
        ListAppender<ILoggingEvent> logs = captureLogs();

        for (int i = 0; i < 2; i++) {
            jdbc.update("UPDATE session_stock SET next_attempt_at = NOW(6) WHERE session_id = 30");
            cleanup.cleanDue();
        }
        assertThat(stuck.value()).isZero();

        jdbc.update("UPDATE session_stock SET next_attempt_at = NOW(6) WHERE session_id = 30");
        cleanup.cleanDue();
        assertThat(stuck.value()).isEqualTo(1.0);
        assertThat(violations.count() - before).isEqualTo(3.0);
        assertThat(logs.list)
                .filteredOn(e -> e.getLevel() == Level.WARN)
                .hasSize(3)
                .last()
                .satisfies(
                        e -> assertThat(e.getFormattedMessage()).contains("3번째").contains("sessionId=30"));

        jdbc.update("UPDATE orders SET status = 'REFUNDED' WHERE order_id = 'o-30'");
        jdbc.update("UPDATE session_stock SET next_attempt_at = NOW(6) WHERE session_id = 30");
        assertThat(cleanup.cleanDue()).isEqualTo(1);
        assertThat(stuck.value()).isZero();
    }

    @Test
    @DisplayName("정리 자체가 실패하면 미룬 횟수를 올리지 않고 실패 로그를 남긴다. 미루기와 구분된다")
    void failureIsNotCountedAsPostponement() {
        readySession(31L, 10);
        inventory.markDeleted(31L);
        ListAppender<ILoggingEvent> logs = captureLogs();
        jdbc.update("RENAME TABLE seat_inventory TO seat_inventory_off");
        try {
            for (int i = 0; i < 4; i++) {
                jdbc.update("UPDATE session_stock SET next_attempt_at = NOW(6) WHERE session_id = 31");
                assertThat(cleanup.cleanDue()).isZero();
            }
        } finally {
            jdbc.update("RENAME TABLE seat_inventory_off TO seat_inventory");
        }

        assertThat(jdbc.queryForObject(
                        "SELECT cleanup_postponed FROM session_stock WHERE session_id = 31", Integer.class))
                .isZero();
        assertThat(meters.get(MetricNames.CLEANUP_STUCK_SESSIONS).gauge().value())
                .isZero();
        assertThat(logs.list)
                .filteredOn(e -> e.getLevel() == Level.WARN)
                .hasSize(4)
                .allSatisfy(e -> assertThat(e.getFormattedMessage()).contains("회차 정리에 실패했다"));
    }

    @Test
    @DisplayName("DELETED 마커는 마커가 된 시각부터 보존 기간(7일)이 지나야 지운다. 정리 중인 회차와 최근 마커는 남는다")
    void purgesMarkersAfterRetention() {
        readySession(40L, 5);
        readySession(41L, 5);
        inventory.markDeleted(40L);
        inventory.markDeleted(41L);
        assertThat(cleanup.cleanDue()).isEqualTo(2);
        // 아직 한 번도 만들어지지 않은 회차의 삭제 이벤트도 마커 행을 남긴다
        inventory.markDeleted(42L);
        readySession(43L, 5);
        inventory.markDeleted(43L);
        assertThat(markerAgeIsSet(40L)).isTrue();
        assertThat(markerAgeIsSet(41L)).isTrue();
        assertThat(markerAgeIsSet(42L)).isTrue();
        assertThat(markerAgeIsSet(43L)).as("정리 중(DELETING)이라 아직 마커가 아니다").isFalse();

        jdbc.update("UPDATE session_stock SET deleted_at = TIMESTAMPADD(DAY, -8, NOW(6)) WHERE session_id IN (40, 42)");
        jdbc.update("UPDATE session_stock SET deleted_at = TIMESTAMPADD(DAY, -6, NOW(6)) WHERE session_id = 41");
        cleanup.cleanDue();

        assertThat(stockRows(40L)).as("8일 지난 마커").isZero();
        assertThat(stockRows(42L)).as("8일 지난 마커(재고를 만든 적 없는 회차)").isZero();
        assertThat(stockRows(41L)).as("6일 지난 마커").isEqualTo(1);
        assertThat(stockRows(43L)).as("정리를 마친 직후 새 마커").isEqualTo(1);
    }

    private boolean markerAgeIsSet(long sessionId) {
        return jdbc.queryForObject(
                "SELECT deleted_at IS NOT NULL FROM session_stock WHERE session_id = ?", Boolean.class, sessionId);
    }

    private int stockRows(long sessionId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM session_stock WHERE session_id = ?", Integer.class, sessionId);
    }

    private ListAppender<ILoggingEvent> captureLogs() {
        Logger logger = (Logger) LoggerFactory.getLogger(SessionCleanupService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logAppenders.add(appender);
        return appender;
    }

    @AfterEach
    void detachLogs() {
        Logger logger = (Logger) LoggerFactory.getLogger(SessionCleanupService.class);
        logAppenders.forEach(logger::detachAppender);
        logAppenders.clear();
    }

    private final List<ListAppender<ILoggingEvent>> logAppenders = new ArrayList<>();

    @Test
    @DisplayName("만료 전 점유가 남아 있으면 정리를 미룬다")
    void postponesWhileHoldAlive() {
        readySession(4L, 10);
        jdbc.update(
                "UPDATE seat_inventory SET status = 'HELD', hold_id = ?, holder_id = 1, expires_at = ?"
                        + " WHERE session_id = 4 AND seat_id = 1",
                UUID.randomUUID().toString(),
                Timestamp.from(Instant.now().plus(5, ChronoUnit.MINUTES)));
        inventory.markDeleted(4L);

        assertThat(cleanup.cleanDue()).isZero();
        assertThat(inventoryCount(4L)).isEqualTo(10);
    }

    @Test
    @DisplayName("정리가 끝난 회차에 늦게 온 Created·Updated는 재고를 되살리지 못한다")
    void lateCreatedEventDoesNotRecreateInventory() {
        readySession(5L, 10);
        inventory.markDeleted(5L);
        cleanup.cleanDue();

        tx.executeWithoutResult(status -> inventory.requestInventory(5L));

        assertThat(inventory.processPending()).isZero();
        assertThat(inventoryCount(5L)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM session_stock WHERE session_id = 5", String.class))
                .isEqualTo("DELETED");
    }

    @Test
    @DisplayName("정리된 회차의 주문에 늦게 온 결제 응답은 오류 없이 무시한다")
    void latePaymentEventAfterCleanupIsIgnored(
            @Autowired OrderSagaService saga, @Autowired tools.jackson.databind.ObjectMapper mapper) {
        EventEnvelope envelope = new EventEnvelope(
                UUID.randomUUID().toString(),
                "PaymentApproved",
                "2026-12-06T12:00:00.000+09:00",
                "o-gone",
                mapper.readTree("{\"orderId\":\"o-gone\",\"paymentId\":\"p-1\"}"));

        assertThatCode(() -> saga.handlePaymentEvent(envelope)).doesNotThrowAnyException();
        assertThat(count("orders", 1L)).isZero();
    }

    @Test
    @DisplayName("보존 기간이 지난 멱등 키만 지운다")
    void purgesOldIdempotencyKeys() {
        jdbc.update(
                "INSERT INTO idempotency_key (user_id, scope, idem_key, created_at) VALUES (1, 's', ?, ?)",
                UUID.randomUUID().toString(),
                Timestamp.from(Instant.now().minus(3, ChronoUnit.DAYS)));
        jdbc.update(
                "INSERT INTO idempotency_key (user_id, scope, idem_key, created_at) VALUES (2, 's', ?, ?)",
                UUID.randomUUID().toString(),
                Timestamp.from(Instant.now()));

        cleanup.cleanDue();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_key", Integer.class))
                .isEqualTo(1);
    }
}
