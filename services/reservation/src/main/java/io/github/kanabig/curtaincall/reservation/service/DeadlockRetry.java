package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 교착(MySQL 1213)으로 롤백된 작업을 새 트랜잭션에서 다시 한다. 트랜잭션 바깥에서 감싸야 한다. 이미 트랜잭션 안이면 롤백된 것이 바깥 트랜잭션이라 다시 하지
 * 않는다. 잠금 대기 시간 초과(1205)는 그대로 던진다.
 */
@Component
class DeadlockRetry {

    static final int MAX_RETRIES = 3;

    private static final int DEADLOCK_ERROR_CODE = 1213;
    private static final Logger log = LoggerFactory.getLogger(DeadlockRetry.class);

    private final MeterRegistry meterRegistry;

    DeadlockRetry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    <T> T run(String operation, Supplier<T> action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return action.get();
        }
        for (int retried = 0; ; retried++) {
            try {
                return action.get();
            } catch (PessimisticLockingFailureException e) {
                if (!isDeadlock(e)) {
                    throw e;
                }
                if (retried == MAX_RETRIES) {
                    count(operation, "exhausted");
                    log.warn("교착이 반복돼 포기한다: operation={}", operation, e);
                    throw new BusinessException(ReservationErrorCode.LOCK_CONTENTION);
                }
                count(operation, "retried");
                log.info("교착으로 롤백돼 다시 한다: operation={}, retry={}", operation, retried + 1);
                pause();
            }
        }
    }

    private static boolean isDeadlock(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                return sql.getErrorCode() == DEADLOCK_ERROR_CODE;
            }
        }
        return false;
    }

    /** 교착한 상대와 같은 순간에 다시 부딪히지 않게 간격을 흩는다. */
    private static void pause() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(10, 50));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ReservationErrorCode.LOCK_CONTENTION);
        }
    }

    private void count(String operation, String result) {
        meterRegistry
                .counter(
                        MetricNames.DEADLOCK_RETRY,
                        MetricNames.TAG_OPERATION,
                        operation,
                        MetricNames.TAG_RESULT,
                        result)
                .increment();
    }
}
