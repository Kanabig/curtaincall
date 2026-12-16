package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.github.kanabig.curtaincall.reservation.repository.ResultRecordRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** [RSV-12] 점유 집계를 묶음으로 쓸 때의 실패 되돌리기와 버림 건수. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false",
            "curtaincall.hold.stats-flush-interval=1h"
        })
@DirtiesContext
class HoldStatsFlushTests extends OrderIntegrationTest {

    /** 한 묶음(500건)을 넘겨 두 번에 나눠 쓰게 한다. */
    private static final int USERS = 600;

    @Autowired
    HoldStatsRecorder recorder;

    @Autowired
    MeterRegistry meters;

    @MockitoSpyBean
    ResultRecordRepository repository;

    private void recordAll() {
        for (long user = 1; user <= USERS; user++) {
            recorder.record(SESSION, user, "conflict");
        }
    }

    private int sum(String column) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(" + column + "), 0) FROM user_hold_stats WHERE session_id = ?",
                Integer.class,
                SESSION);
    }

    @Test
    @DisplayName("[RSV-12] 실패한 묶음만 다음 주기에 다시 써서 성공한 묶음이 두 번 더해지지 않는다")
    void retriesOnlyFailedChunk() {
        recorder.flush();
        AtomicInteger writes = new AtomicInteger();
        doAnswer(call -> {
                    // 두 번째 묶음은 쓴 뒤에 실패해 롤백돼야 한다
                    Object written = call.callRealMethod();
                    if (writes.incrementAndGet() == 2) {
                        throw new IllegalStateException("쓰기 실패");
                    }
                    return written;
                })
                .when(repository)
                .addHoldStats(anyLong(), anyList());
        recordAll();

        recorder.flush();
        assertThat(sum("attempts")).isEqualTo(500);

        recorder.flush();
        assertThat(sum("attempts")).isEqualTo(USERS);
        assertThat(jdbc.queryForObject("SELECT MAX(attempts) FROM user_hold_stats", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("[RSV-12] 닫기가 끝난 회차의 집계는 쓰지 않고 버린 건수만큼 센다")
    void countsDroppedRows() {
        recorder.flush();
        jdbc.update("UPDATE session_stock SET status = 'CLOSED' WHERE session_id = ?", SESSION);
        double before = meters.counter(MetricNames.HOLD_STATS_DROPPED).count();
        recordAll();

        recorder.flush();

        assertThat(meters.counter(MetricNames.HOLD_STATS_DROPPED).count() - before)
                .isEqualTo(USERS);
        assertThat(sum("attempts")).isZero();
    }
}
