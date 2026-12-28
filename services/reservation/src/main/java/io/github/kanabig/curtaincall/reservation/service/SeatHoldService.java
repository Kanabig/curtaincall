package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.error.CommonErrorCode;
import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.reservation.config.HoldProperties;
import io.github.kanabig.curtaincall.reservation.entity.OwnHold;
import io.github.kanabig.curtaincall.reservation.entity.SeatHold;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.github.kanabig.curtaincall.reservation.repository.SeatHoldRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

/** [RSV-1~4] 좌석 점유와 해제. 점유 방법은 {@link SeatHoldStrategy}에 맡긴다. */
@Service
public class SeatHoldService {

    private final SeatHoldStrategy strategy;
    private final SeatHoldRepository repository;
    private final HoldProperties properties;
    private final MeterRegistry meterRegistry;
    private final HoldStatsRecorder statsRecorder;
    private final DeadlockRetry deadlockRetry;
    private final Clock clock = Clock.systemUTC();

    public SeatHoldService(
            SeatHoldStrategy strategy,
            SeatHoldRepository repository,
            HoldProperties properties,
            MeterRegistry meterRegistry,
            HoldStatsRecorder statsRecorder,
            DeadlockRetry deadlockRetry) {
        this.strategy = strategy;
        this.repository = repository;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.statsRecorder = statsRecorder;
        this.deadlockRetry = deadlockRetry;
    }

    public SeatHold hold(long sessionId, long userId, List<Long> requestedSeatIds) {
        List<Long> seatIds = normalize(requestedSeatIds);

        long start = System.nanoTime();
        String result = "error";
        try {
            SeatHold hold = deadlockRetry.run("hold", () -> strategy.hold(sessionId, userId, seatIds));
            result = "success";
            return hold;
        } catch (BusinessException e) {
            Optional<SeatHold> same = sameHold(e, sessionId, userId, seatIds);
            if (same.isPresent()) {
                // 처음 요청에서 이미 센 점유다
                result = null;
                return same.get();
            }
            // 판매 중이 아닌 회차의 요청은 점유 시도로 세지 않는다
            result = e.errorCode() == ReservationErrorCode.SESSION_NOT_ON_SALE ? null : resultOf(e);
            throw e;
        } finally {
            if (result != null) {
                // 메모리 카운터만 올린다. DB 쓰기는 HoldStatsRecorder가 주기적으로 모아서 한다
                statsRecorder.record(sessionId, userId, result);
                Timer.builder(MetricNames.SEAT_HOLD)
                        .tag(MetricNames.TAG_RESULT, result)
                        .publishPercentileHistogram()
                        .register(meterRegistry)
                        .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            }
        }
    }

    /**
     * 같은 좌석을 다시 요청하면 내 점유에 걸려 실패한다. 그 점유를 그대로 돌려줘 응답 유실 뒤의 재시도를 받는다. 비관적 락 전략은 한도를 좌석보다 먼저 보므로 한도 초과도
     * 대상이다.
     */
    private Optional<SeatHold> sameHold(BusinessException e, long sessionId, long userId, List<Long> seatIds) {
        if (e.errorCode() != ReservationErrorCode.SEAT_ALREADY_HELD
                && e.errorCode() != ReservationErrorCode.PURCHASE_LIMIT_EXCEEDED) {
            return Optional.empty();
        }
        return myHolds(sessionId, userId).stream()
                .filter(hold -> !hold.paying() && hold.seatIds().equals(seatIds))
                .map(hold -> new SeatHold(hold.holdId(), seatIds, hold.expiresAt()))
                .findFirst();
    }

    /** 응답을 놓쳤거나 화면을 다시 연 사용자가 자기 점유를 되찾는다. 판매가 끝난 회차도 조회는 된다. */
    public List<OwnHold> myHolds(long sessionId, long userId) {
        return repository.findOwnHolds(sessionId, userId, clock.instant());
    }

    /** 본인 점유만 풀 수 있다. 결제가 진행 중이면 409, 없거나, 이미 확정·만료되어 넘어갔거나, 남의 점유면 같은 404다. */
    public void release(String holdId, long userId) {
        if (deadlockRetry.run("release", () -> repository.release(holdId, userId)) == 0) {
            throw new BusinessException(
                    repository.isPaying(holdId, userId)
                            ? ReservationErrorCode.HOLD_PAYMENT_IN_PROGRESS
                            : ReservationErrorCode.HOLD_NOT_FOUND);
        }
    }

    private List<Long> normalize(List<Long> seatIds) {
        List<Long> sorted = seatIds.stream().distinct().sorted().toList();
        if (sorted.size() != seatIds.size()) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "중복된 좌석이 있다");
        }
        if (sorted.isEmpty() || sorted.size() > properties.purchaseLimit()) {
            throw new BusinessException(
                    CommonErrorCode.INVALID_REQUEST, "좌석은 1~%d개를 고를 수 있다".formatted(properties.purchaseLimit()));
        }
        return sorted;
    }

    private static String resultOf(BusinessException e) {
        if (e.errorCode() == ReservationErrorCode.SEAT_ALREADY_HELD) {
            return "conflict";
        }
        if (e.errorCode() == ReservationErrorCode.PURCHASE_LIMIT_EXCEEDED) {
            return "limit_exceeded";
        }
        return "error";
    }
}
