package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.error.CommonErrorCode;
import io.github.kanabig.curtaincall.reservation.config.HoldProperties;
import io.github.kanabig.curtaincall.reservation.entity.SeatHold;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.github.kanabig.curtaincall.reservation.repository.SeatHoldRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 조건부 UPDATE 한 문장으로 좌석을 잡는다. 같은 사용자의 요청은 한도 행의 {@code FOR UPDATE}로 직렬화하고, 다른 사용자끼리는 좌석 행 락만 겹친다. 좌석은 항상 오름차순으로
 * 갱신해 잠금 순서를 맞춘다.
 */
@Component
@ConditionalOnProperty(
        prefix = "curtaincall.hold",
        name = "strategy",
        havingValue = "conditional-update",
        matchIfMissing = true)
public class ConditionalUpdateSeatHoldStrategy implements SeatHoldStrategy {

    private final SeatHoldRepository repository;
    private final HoldProperties properties;
    private final TransactionTemplate tx;
    private final SessionFence fence;
    private final Clock clock = Clock.systemUTC();

    public ConditionalUpdateSeatHoldStrategy(
            SeatHoldRepository repository,
            HoldProperties properties,
            PlatformTransactionManager transactionManager,
            SessionFence fence) {
        this.repository = repository;
        this.properties = properties;
        // REPEATABLE READ면 조건에 안 맞는 좌석 행의 잠금이 커밋까지 남아, hold_id 인덱스부터 잠그는 주문 생성·해제와 교착한다
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.fence = fence;
    }

    @Override
    public SeatHold hold(long sessionId, long userId, List<Long> seatIds) {
        // 사전 확인: 이미 유효 점유·판매된 좌석이 있으면 한도 행을 쓰지 않고 바로 거절한다. 최적화일 뿐이고 최종 판정은 아래 조건부 UPDATE가 한다
        List<Long> taken = repository.findUnavailable(sessionId, seatIds, clock.instant());
        if (!taken.isEmpty()) {
            // 닫힌 회차는 좌석 사정과 상관없이 같은 오류를 준다
            fence.requireOpen(sessionId);
            throw conflict(sessionId, seatIds, taken);
        }
        repository.ensureQuotaRow(userId, sessionId);
        try {
            return tx.execute(status -> doHold(sessionId, userId, seatIds));
        } catch (SeatConflict e) {
            // 롤백이 끝난 뒤에 어느 좌석이 막았는지 읽는다
            throw conflict(sessionId, seatIds, null);
        }
    }

    private SeatHold doHold(long sessionId, long userId, List<Long> seatIds) {
        // 잠금 읽기 두 문장이 먼저여야 한다. READ COMMITTED라 뒤의 조회는 문장마다 새로 읽으므로, 한도 행을 얻은 뒤에 세면 같은 사용자의 앞선 점유가 보인다
        fence.requireOpen(sessionId);
        if (!repository.lockQuotaRow(userId, sessionId)) {
            throw new BusinessException(ReservationErrorCode.SESSION_NOT_ON_SALE, "회차 재고가 방금 준비됐다. 다시 시도한다");
        }
        Instant now = clock.instant();
        int owned = repository.countOwned(sessionId, userId, now);
        if (owned + seatIds.size() > properties.purchaseLimit()) {
            throw new BusinessException(
                    ReservationErrorCode.PURCHASE_LIMIT_EXCEEDED,
                    "회차당 최대 %d매, 이미 %d매 보유".formatted(properties.purchaseLimit(), owned));
        }
        String holdId = UUID.randomUUID().toString();
        Instant expiresAt = now.plus(properties.ttl());
        int updated = repository.holdSeats(sessionId, userId, holdId, seatIds, now, expiresAt);
        if (updated != seatIds.size()) {
            throw new SeatConflict();
        }
        return new SeatHold(holdId, seatIds, expiresAt);
    }

    /** @param knownUnavailable 사전 확인에서 이미 읽은 점유 불가 좌석. 없으면(null) 다시 읽는다 */
    private BusinessException conflict(long sessionId, List<Long> seatIds, List<Long> knownUnavailable) {
        List<Long> missing = repository.findMissing(sessionId, seatIds);
        if (!missing.isEmpty()) {
            return new BusinessException(CommonErrorCode.INVALID_REQUEST, "회차에 없는 좌석").with("seatIds", missing);
        }
        List<Long> unavailable = knownUnavailable != null
                ? knownUnavailable
                : repository.findUnavailable(sessionId, seatIds, clock.instant());
        return new BusinessException(
                        ReservationErrorCode.SEAT_ALREADY_HELD,
                        "좌석 %d개 중 %d개를 다른 사용자가 점유 중".formatted(seatIds.size(), unavailable.size()))
                .with("seatIds", unavailable);
    }

    /** 바뀐 행 수가 모자라 롤백해야 할 때 트랜잭션 콜백에서 던진다. */
    private static final class SeatConflict extends RuntimeException {
        SeatConflict() {
            super(null, null, false, false);
        }
    }
}
