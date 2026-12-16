package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** 라운드 하나의 봇 집계. 봇 스레드가 카운터를 올리고 엔진이 읽는다. 메모리에만 있다. */
public class RoundRun {

    final long roundId;
    final long sessionId;
    final Instant saleOpenAt;
    /** 이 라운드 크기의 설정. */
    final ScaleProperties.Settings settings;

    final int bots;
    /** 봇별 반응 간격(ms). 봇 번호 n의 값은 n-1번 칸. 0이면 아직 정해지지 않았다. */
    final long[] reactionMillis;

    final AtomicInteger entered = new AtomicInteger();
    final AtomicInteger admitted = new AtomicInteger();
    // succeeded·failed·refunded·latePayments는 봇 수가 아니라 횟수다. 한 봇이 다시 사면 여러 번 오른다
    final AtomicInteger finished = new AtomicInteger();
    final AtomicInteger attempts = new AtomicInteger();
    final AtomicInteger succeeded = new AtomicInteger();
    final AtomicInteger conflicts = new AtomicInteger();
    final AtomicInteger confirmed = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final AtomicInteger throttled = new AtomicInteger();
    final AtomicInteger unprepared = new AtomicInteger();
    /** 점유가 끝날 즈음에 결제를 시작한 봇 수. */
    final AtomicInteger latePayments = new AtomicInteger();
    /** 결제 중 좌석을 잃어 환불로 끝난 주문 수. */
    final AtomicInteger refunded = new AtomicInteger();
    /** 취소가 끝나(CANCELLED) 좌석이 풀린 주문 수. */
    final AtomicInteger cancelled = new AtomicInteger();
    /** 취소 요청이 거절되거나 끝나지 못한 수. */
    final AtomicInteger cancelFailed = new AtomicInteger();
    /** 매진 대기에서 풀려나 입장한 봇 수. */
    final AtomicInteger admittedAfterSoldOut = new AtomicInteger();
    /** 매진 뒤에 점유에 성공한 수(취소로 풀린 좌석). */
    final AtomicInteger heldAfterSoldOut = new AtomicInteger();
    /** 봇이 확정한 좌석이 나온 횟수. 2 이상이면 초과 판매다. */
    final Map<Long, Integer> confirmedSeats = new ConcurrentHashMap<>();

    final AtomicLong soldOutAtMillis = new AtomicLong(-1);
    volatile List<SeatInfo> seats = List.of();
    /** 이번 라운드에서 뛸 봇 수. 대기실이 끝날 때 정해지며 봇은 1번부터 이 수까지만 뛴다. */
    volatile int botLimit;
    /** botLimit이 정해졌다. 봇은 오픈 뒤 이 값을 보고 뛸지 정한다. */
    volatile boolean botLimitFixed;

    /** 취소표 구간이 시작됐다. 취소 봇은 이 값을 보고 움직인다. */
    volatile boolean released;

    volatile boolean stopped;
    volatile boolean done;
    volatile Future<?> task;

    RoundRun(long roundId, long sessionId, Instant saleOpenAt, ScaleProperties.Settings settings) {
        this.roundId = roundId;
        this.sessionId = sessionId;
        this.saleOpenAt = saleOpenAt;
        this.settings = settings;
        this.bots = settings.bots();
        this.botLimit = bots;
        this.reactionMillis = new long[bots];
    }

    public long roundId() {
        return roundId;
    }

    public long sessionId() {
        return sessionId;
    }

    public boolean active() {
        return !done && !stopped;
    }

    /** 팔린 좌석이 전체 좌석 수에 이르면 처음 본 시각을 매진 시각으로 잡는다. */
    void markSoldOutIfFull(int sold, long nowMillis) {
        if (!seats.isEmpty() && sold >= seats.size()) {
            soldOutAtMillis.compareAndSet(-1, nowMillis);
        }
    }

    /** 뛰는 봇들의 반응 간격 분포. 봇이 없으면 null. */
    public ReactionProfile reactionProfile() {
        long[] sampled = Arrays.stream(reactionMillis, 0, Math.min(botLimit, reactionMillis.length))
                .filter(v -> v > 0)
                .sorted()
                .toArray();
        if (sampled.length == 0) {
            return null;
        }
        return new ReactionProfile(
                sampled.length,
                sampled[0],
                sampled[sampled.length / 2],
                sampled[Math.min(sampled.length - 1, (int) (sampled.length * 0.9))],
                sampled[sampled.length - 1]);
    }

    void recordConfirmed(List<Long> seatIds) {
        seatIds.forEach(id -> confirmedSeats.merge(id, 1, Integer::sum));
    }

    /** 취소를 요청하기 직전에 부른다. 좌석이 풀려 다시 팔려도 초과 판매로 세지 않게 먼저 뺀다. */
    void recordCancelRequested(List<Long> seatIds) {
        seatIds.forEach(id -> confirmedSeats.computeIfPresent(id, (key, count) -> count > 1 ? count - 1 : null));
    }

    boolean soldOut() {
        return soldOutAtMillis.get() >= 0;
    }

    int duplicateSeats() {
        return confirmedSeats.values().stream().mapToInt(count -> count - 1).sum();
    }

    String summary() {
        return "round=%d session=%d bots=%d limit=%d entered=%d admitted=%d finished=%d attempts=%d succeeded=%d conflicts=%d confirmed=%d failed=%d latePay=%d refunded=%d cancelled=%d cancelFailed=%d reentered=%d heldAfterSoldOut=%d soldOut=%s duplicates=%d reaction=%s"
                .formatted(
                        roundId,
                        sessionId,
                        bots,
                        botLimit,
                        entered.get(),
                        admitted.get(),
                        finished.get(),
                        attempts.get(),
                        succeeded.get(),
                        conflicts.get(),
                        confirmed.get(),
                        failed.get(),
                        latePayments.get(),
                        refunded.get(),
                        cancelled.get(),
                        cancelFailed.get(),
                        admittedAfterSoldOut.get(),
                        heldAfterSoldOut.get(),
                        soldOut(),
                        duplicateSeats(),
                        reactionProfile());
    }
}
