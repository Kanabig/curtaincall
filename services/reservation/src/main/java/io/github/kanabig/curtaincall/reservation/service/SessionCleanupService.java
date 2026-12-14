package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.config.CleanupProperties;
import io.github.kanabig.curtaincall.reservation.config.SeatInventoryProperties;
import io.github.kanabig.curtaincall.reservation.repository.SessionCleanupRepository;
import io.github.kanabig.curtaincall.reservation.repository.SessionCleanupRepository.Target;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * [RND-8] 삭제된 회차(DELETING)의 재고·점유·주문·예매·결과용 기록을 청크 단위로 지운다. 삭제는 닫기 완료 뒤에만 오므로 진행 중인 일이 없어야 한다. 그런데도 결제·환불 중인 주문이나 만료 전 점유가 있으면 경고와 지표를 남기고 지우지 않은 채 다음 주기에 다시 본다.
 * 지운 뒤 늦게 도착한 결제 응답은 주문이 없어 {@link OrderSagaService}가 무시한다. 한 회차를 인스턴스 하나만 잡고(SKIP LOCKED), 같은 회차를 다시 처리해도 결과가 같다.
 */
@Service
public class SessionCleanupService {

    private static final Logger log = LoggerFactory.getLogger(SessionCleanupService.class);

    private final SessionCleanupRepository repository;
    private final CleanupProperties properties;
    private final SeatInventoryProperties inventory;
    private final TransactionTemplate tx;
    private final Counter invariantViolations;
    private final Clock clock = Clock.systemUTC();

    public SessionCleanupService(
            SessionCleanupRepository repository,
            CleanupProperties properties,
            SeatInventoryProperties inventory,
            TransactionTemplate tx,
            MeterRegistry meters) {
        this.repository = repository;
        this.properties = properties;
        this.inventory = inventory;
        this.tx = tx;
        this.invariantViolations = Counter.builder(MetricNames.CLEANUP_INVARIANT_VIOLATIONS)
                .description("삭제된 회차를 정리하려는데 진행 중인 일이 남아 있던 횟수")
                .register(meters);
    }

    /** 정리할 시각이 된 회차를 한 번에 최대 {@code maxPerRun}개 처리하고, 오래된 멱등 키를 지운다. 정리를 끝낸 회차 수를 돌려준다. */
    public int cleanDue() {
        int done = 0;
        for (int i = 0; i < inventory.maxPerRun(); i++) {
            Instant now = clock.instant();
            Optional<Long> claimed =
                    tx.execute(status -> repository.claimNextDeleting(now, now.plus(inventory.lease())));
            if (claimed == null || claimed.isEmpty()) {
                break;
            }
            if (clean(claimed.get())) {
                done++;
            }
        }
        purgeIdempotencyKeys();
        purgeMarkers();
        return done;
    }

    private boolean clean(long sessionId) {
        try {
            if (repository.hasInFlight(sessionId, clock.instant())) {
                int postponed =
                        repository.postponeInFlight(sessionId, clock.instant().plus(properties.retryDelay()));
                invariantViolations.increment();
                log.warn(
                        "닫힌 회차에 진행 중인 일이 남아 정리를 미뤘다({}번째). 결제·환불 메시지가 DLT에 있는지 확인한다: sessionId={}",
                        postponed,
                        sessionId);
                return false;
            }
            long total = 0;
            for (Target target : Target.values()) {
                total += deleteAll(target, sessionId);
            }
            repository.finish(sessionId);
            log.info("삭제된 회차의 기록을 정리했다: sessionId={} rows={}", sessionId, total);
            return true;
        } catch (RuntimeException e) {
            log.warn("회차 정리에 실패했다. 임대가 끝나면 다시 시도한다: sessionId={}", sessionId, e);
            return false;
        }
    }

    private long deleteAll(Target target, long sessionId) {
        long total = 0;
        int deleted;
        do {
            deleted = repository.deleteChunk(target, sessionId, properties.chunkSize());
            total += deleted;
            if (deleted == properties.chunkSize()) {
                LockSupport.parkNanos(properties.chunkPause().toNanos());
            }
        } while (deleted == properties.chunkSize());
        return total;
    }

    private void purgeIdempotencyKeys() {
        try {
            Instant before = clock.instant().minus(properties.idempotencyRetention());
            int deleted;
            do {
                deleted = repository.deleteIdempotencyKeys(before, properties.chunkSize());
            } while (deleted == properties.chunkSize());
        } catch (RuntimeException e) {
            log.warn("멱등 키 정리에 실패했다", e);
        }
    }

    private void purgeMarkers() {
        try {
            Instant before = clock.instant().minus(properties.markerRetention());
            int deleted;
            do {
                deleted = repository.deleteMarkers(before, properties.chunkSize());
            } while (deleted == properties.chunkSize());
        } catch (RuntimeException e) {
            log.warn("삭제 마커 정리에 실패했다", e);
        }
    }
}
