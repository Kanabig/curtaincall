package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 남의 점유석(좌석 1)과 빈 좌석(좌석 2)을 함께 요청한 점유와, 그 점유를 hold_id로 잠그는 요청의 교착. 점유 UPDATE를 좌석 2에서 멈춰 놓고 상대를 시작해 순서를
 * 고정한다.
 */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
class HoldDeadlockTests extends OrderIntegrationTest {

    private static final long OTHER = 200L;
    // 상대는 자기 인덱스 항목 앞의 갭만 잠근다. 새 hold_id가 늘 그 갭에 들어가도록 가장 큰 값을 쓴다
    private static final String HOLD_ID = "ffffffff-ffff-ffff-ffff-ffffffffffff";

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MySQLContainer mysql;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void orderCreationDoesNotDeadlockWithConflictingHold() throws Exception {
        double before = deadlocks();

        race(false, () -> orderService.createOrder(USER, SESSION, key(), HOLD_ID));

        assertThat(deadlocks()).isEqualTo(before);
    }

    @Test
    void releaseDoesNotDeadlockWithConflictingHold() throws Exception {
        double before = deadlocks();

        race(false, () -> holdService.release(HOLD_ID, USER));

        assertThat(deadlocks()).isEqualTo(before);
    }

    /** 점유 UPDATE가 남의 점유석에서 한 번 기다리면 READ COMMITTED에서도 그 잠금이 남는다. 이때의 교착은 재시도로 넘긴다. */
    @Test
    void orderCreationIsRetriedWhenConflictingHoldHadToWaitForTheSeat() throws Exception {
        double before = deadlocks();

        race(true, () -> orderService.createOrder(USER, SESSION, key(), HOLD_ID));

        assertThat(deadlocks()).isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class))
                .isEqualTo(1);
    }

    private void race(boolean waitOnHeldSeat, Runnable target) throws Exception {
        seedEnoughSeatsForHoldIndex();
        jdbc.update("INSERT INTO user_session_quota (user_id, session_id) VALUES (?, ?)", OTHER, SESSION);
        try (Connection quotaGate = dataSource.getConnection();
                Connection heldSeatGate = dataSource.getConnection();
                Connection freeSeatGate = dataSource.getConnection()) {
            lock(quotaGate, "SELECT * FROM user_session_quota WHERE user_id = 200 AND session_id = 1 FOR UPDATE");
            lock(freeSeatGate, "SELECT * FROM seat_inventory WHERE session_id = 1 AND seat_id = 2 FOR UPDATE");

            // 사전 확인은 좌석 1이 비어 있을 때 통과하고 한도 행에서 기다린다
            CompletableFuture<Void> conflicting = CompletableFuture.runAsync(() -> hold(OTHER, 1L, 2L));
            awaitLock("user_session_quota", "200, 1", new CompletableFuture<>());
            jdbc.update(
                    "UPDATE seat_inventory SET status = 'HELD', hold_id = ?, holder_id = ?,"
                            + " expires_at = UTC_TIMESTAMP(6) + INTERVAL 5 MINUTE WHERE session_id = 1 AND seat_id = 1",
                    HOLD_ID,
                    USER);
            if (waitOnHeldSeat) {
                lock(heldSeatGate, "SELECT * FROM seat_inventory WHERE session_id = 1 AND seat_id = 1 FOR UPDATE");
                quotaGate.commit();
                awaitLock("seat_inventory", "1, 1", new CompletableFuture<>());
                heldSeatGate.commit();
            } else {
                quotaGate.commit();
            }
            awaitLock("seat_inventory", "1, 2", new CompletableFuture<>());
            CompletableFuture<Void> other = CompletableFuture.runAsync(target);
            // 점유가 좌석 1을 잠그고 있으면 거기서 기다리고, 아니면 막히지 않고 끝난다
            awaitLock("seat_inventory", "1, 1", other);
            freeSeatGate.commit();

            other.get(10, TimeUnit.SECONDS);
            assertThat(conflicting)
                    .failsWithin(10, TimeUnit.SECONDS)
                    .withThrowableThat()
                    .withMessageContaining("다른 사용자가 점유 중");
        }
    }

    /** 좌석이 몇 행뿐이면 hold_id 조회가 인덱스 대신 PK를 훑어 운영과 다른 순서로 잠근다. */
    private void seedEnoughSeatsForHoldIndex() {
        for (int id = 21; id <= 500; id++) {
            jdbc.update("INSERT INTO seat_inventory (session_id, seat_id, grade, price) VALUES (1, ?, 'R', 1)", id);
        }
        jdbc.execute("ANALYZE TABLE seat_inventory");
    }

    private static void lock(Connection connection, String sql) throws SQLException {
        connection.setAutoCommit(false);
        connection.createStatement().executeQuery(sql);
    }

    private double deadlocks() {
        return meterRegistry.find(MetricNames.DEADLOCK_RETRY).counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }

    /** 그 행의 잠금을 기다리는 트랜잭션이 생기거나 {@code task}가 끝날 때까지 기다린다. 잠금 현황은 root만 읽을 수 있다. */
    private void awaitLock(String table, String key, CompletableFuture<?> task) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (Connection root = DriverManager.getConnection(mysql.getJdbcUrl(), "root", mysql.getPassword());
                var statement = root.prepareStatement("SELECT COUNT(*) FROM performance_schema.data_locks"
                        + " WHERE lock_status = 'WAITING' AND object_name = ? AND lock_data = ?")) {
            statement.setString(1, table);
            statement.setString(2, key);
            while (System.nanoTime() < deadline) {
                var result = statement.executeQuery();
                result.next();
                if (task.isDone() || result.getInt(1) > 0) {
                    return;
                }
                Thread.sleep(20);
            }
        }
        throw new AssertionError("잠금 대기가 생기지 않았다: " + table + " " + key);
    }
}
