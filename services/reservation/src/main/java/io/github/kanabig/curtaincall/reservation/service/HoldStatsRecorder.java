package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.entity.HoldStats;
import io.github.kanabig.curtaincall.reservation.repository.ResultRecordRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * [RSV-12] 사용자별 점유 시도 집계. 점유 경로는 메모리에서 카운터만 올리고 DB에는 쓰지 않는다. 모은 값은 주기적으로 한 번에 더한다. 프로세스가 비정상 종료하면 마지막 주기의
 * 집계가 빠질 수 있다(결과 표시용이라 감수한다).
 */
@Component
public class HoldStatsRecorder {

    private static final Logger log = LoggerFactory.getLogger(HoldStatsRecorder.class);

    private static final int CHUNK = 500;

    private record Key(long sessionId, long userId) {}

    private static final class Tally {
        int attempts;
        int successes;
        int conflicts;
        int limitExceeded;
        Instant firstAttemptAt;
        Instant firstSuccessAt;
        /** 비운 뒤에는 쓰지 않는다. 비우기 직전에 이 카운터를 잡은 쪽은 새 버퍼에서 다시 시작한다. */
        boolean drained;
    }

    private final ResultRecordRepository repository;
    private final TransactionTemplate tx;
    private final Clock clock = Clock.systemUTC();
    private final Counter dropped;
    private volatile Map<Key, Tally> buffer = new ConcurrentHashMap<>();

    public HoldStatsRecorder(ResultRecordRepository repository, TransactionTemplate tx, MeterRegistry meterRegistry) {
        this.repository = repository;
        this.tx = tx;
        this.dropped = Counter.builder(MetricNames.HOLD_STATS_DROPPED)
                .description("닫기가 끝났거나 지워진 회차라서 버린 점유 집계 수")
                .register(meterRegistry);
    }

    /** @param result 점유 결과: success, conflict, limit_exceeded, 그 밖은 시도로만 센다 */
    public void record(long sessionId, long userId, String result) {
        Instant now = clock.instant();
        Key key = new Key(sessionId, userId);
        while (true) {
            Tally c = buffer.computeIfAbsent(key, k -> new Tally());
            synchronized (c) {
                if (c.drained) {
                    continue;
                }
                apply(c, result, now);
                return;
            }
        }
    }

    private static void apply(Tally c, String result, Instant now) {
        c.attempts++;
        if (c.firstAttemptAt == null) {
            c.firstAttemptAt = now;
        }
        switch (result) {
            case "success" -> {
                c.successes++;
                if (c.firstSuccessAt == null) {
                    c.firstSuccessAt = now;
                }
            }
            case "conflict" -> c.conflicts++;
            case "limit_exceeded" -> c.limitExceeded++;
            default -> {}
        }
    }

    /**
     * 모은 집계를 DB에 더한다. 회차별로 {@code CHUNK}건씩 한 트랜잭션으로 쓰고, 실패한 묶음만 다음 주기로 넘긴다. 스케줄러, 결과 조회, 닫기 판정이 부르므로 한 번에 하나만 돈다. 겹치면 뒤의
     * 호출이 앞의 쓰기가 끝나기 전에 돌아간다.
     */
    @Scheduled(fixedDelayString = "${curtaincall.hold.stats-flush-interval:2s}")
    public synchronized void flush() {
        Map<Key, Tally> drained = buffer;
        buffer = new ConcurrentHashMap<>();
        // 회차·사용자 순으로 써서 여러 인스턴스의 잠금 순서를 맞춘다
        Map<Long, List<HoldStats>> bySession = new TreeMap<>();
        drained.forEach((key, c) -> {
            synchronized (c) {
                c.drained = true;
                bySession
                        .computeIfAbsent(key.sessionId(), k -> new ArrayList<>())
                        .add(new HoldStats(
                                key.sessionId(),
                                key.userId(),
                                c.attempts,
                                c.successes,
                                c.conflicts,
                                c.limitExceeded,
                                c.firstAttemptAt,
                                c.firstSuccessAt));
            }
        });
        bySession.forEach((sessionId, deltas) -> {
            deltas.sort(Comparator.comparingLong(HoldStats::userId));
            for (int from = 0; from < deltas.size(); from += CHUNK) {
                write(sessionId, deltas.subList(from, Math.min(from + CHUNK, deltas.size())));
            }
        });
    }

    private void write(long sessionId, List<HoldStats> chunk) {
        try {
            if (!Boolean.TRUE.equals(tx.execute(status -> repository.addHoldStats(sessionId, chunk)))) {
                dropped.increment(chunk.size());
                log.info("닫기가 끝난 회차의 점유 집계를 버린다: sessionId={}, count={}", sessionId, chunk.size());
            }
        } catch (RuntimeException e) {
            log.warn("점유 집계를 반영하지 못했다. 다음 주기에 다시 한다: sessionId={}, count={}", sessionId, chunk.size(), e);
            chunk.forEach(this::putBack);
        }
    }

    private void putBack(HoldStats d) {
        Tally c = buffer.computeIfAbsent(new Key(d.sessionId(), d.userId()), k -> new Tally());
        synchronized (c) {
            c.attempts += d.attempts();
            c.successes += d.successes();
            c.conflicts += d.conflicts();
            c.limitExceeded += d.limitExceeded();
            c.firstAttemptAt = earlier(c.firstAttemptAt, d.firstAttemptAt());
            c.firstSuccessAt = earlier(c.firstSuccessAt, d.firstSuccessAt());
        }
    }

    private static Instant earlier(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isBefore(b) ? a : b;
    }

    @PreDestroy
    void flushOnShutdown() {
        flush();
    }
}
