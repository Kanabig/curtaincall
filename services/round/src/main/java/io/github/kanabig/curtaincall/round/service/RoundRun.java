package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.dto.Reaction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** 라운드 하나의 봇 집계. 봇 스레드가 카운터를 올리고 엔진이 읽는다. 메모리에만 있다. */
public class RoundRun {

    final long roundId;
    final long sessionId;
    final Instant saleOpenAt;
    final int bots;
    final Reaction reaction;

    final AtomicInteger entered = new AtomicInteger();
    final AtomicInteger admitted = new AtomicInteger();
    final AtomicInteger finished = new AtomicInteger();
    final AtomicInteger attempts = new AtomicInteger();
    final AtomicInteger succeeded = new AtomicInteger();
    final AtomicInteger conflicts = new AtomicInteger();
    final AtomicInteger confirmed = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final AtomicInteger throttled = new AtomicInteger();
    final AtomicInteger unprepared = new AtomicInteger();
    /** 봇이 확정한 좌석이 나온 횟수. 2 이상이면 초과 판매다. */
    final Map<Long, Integer> confirmedSeats = new ConcurrentHashMap<>();

    final AtomicLong soldOutAtMillis = new AtomicLong(-1);
    volatile List<SeatInfo> seats = List.of();
    volatile boolean stopped;
    volatile boolean done;
    volatile Future<?> task;
    final AtomicBoolean suspended = new AtomicBoolean();

    RoundRun(long roundId, long sessionId, Instant saleOpenAt, int bots, Reaction reaction) {
        this.roundId = roundId;
        this.sessionId = sessionId;
        this.saleOpenAt = saleOpenAt;
        this.bots = bots;
        this.reaction = reaction;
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

    void recordConfirmed(List<Long> seatIds) {
        seatIds.forEach(id -> confirmedSeats.merge(id, 1, Integer::sum));
    }

    boolean soldOut() {
        return soldOutAtMillis.get() >= 0;
    }

    int duplicateSeats() {
        return confirmedSeats.values().stream().mapToInt(count -> count - 1).sum();
    }

    String summary() {
        return "round=%d session=%d bots=%d entered=%d admitted=%d finished=%d attempts=%d succeeded=%d conflicts=%d confirmed=%d failed=%d soldOut=%s duplicates=%d"
                .formatted(
                        roundId,
                        sessionId,
                        bots,
                        entered.get(),
                        admitted.get(),
                        finished.get(),
                        attempts.get(),
                        succeeded.get(),
                        conflicts.get(),
                        confirmed.get(),
                        failed.get(),
                        soldOut(),
                        duplicateSeats());
    }
}
