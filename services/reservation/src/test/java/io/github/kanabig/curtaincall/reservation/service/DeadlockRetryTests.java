package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

class DeadlockRetryTests {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DeadlockRetry retry = new DeadlockRetry(registry);
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void succeedsAfterTwoDeadlocks() {
        assertThat(retry.run("hold", failing(2, 1213))).isEqualTo("ok");
        assertThat(calls).hasValue(3);
        assertThat(count("retried")).isEqualTo(2);
    }

    @Test
    void givesUpWithRetryableErrorAfterThreeRetries() {
        assertThatThrownBy(() -> retry.run("hold", failing(10, 1213)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.LOCK_CONTENTION));
        assertThat(calls).hasValue(4);
        assertThat(count("exhausted")).isEqualTo(1);
    }

    @Test
    void doesNotRetryLockWaitTimeout() {
        assertThatThrownBy(() -> retry.run("hold", failing(1, 1205))).isInstanceOf(CannotAcquireLockException.class);
        assertThat(calls).hasValue(1);
    }

    private Supplier<String> failing(int times, int errorCode) {
        return () -> {
            if (calls.incrementAndGet() <= times) {
                throw new CannotAcquireLockException("lock", new SQLException("lock", "40001", errorCode));
            }
            return "ok";
        };
    }

    private double count(String result) {
        return registry.counter(MetricNames.DEADLOCK_RETRY, "operation", "hold", "result", result)
                .count();
    }
}
