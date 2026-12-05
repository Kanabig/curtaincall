package io.github.kanabig.curtaincall.demobot.service;

import io.github.kanabig.curtaincall.demobot.dto.Applied;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStatusResponse;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStatusResponse.Status;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** 연습 한 번의 상태와 집계. 봇 스레드가 카운터를 올리고 조회 API가 읽는다. 메모리에만 있다. */
public class PracticeRun {

    final String practiceId;
    final long ownerUserId;
    final long sessionId;
    final Instant saleOpenAt;
    final Instant expiresAt;
    final Applied applied;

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
    volatile boolean expiredServed;

    PracticeRun(
            String practiceId,
            long ownerUserId,
            long sessionId,
            Instant saleOpenAt,
            Instant expiresAt,
            Applied applied) {
        this.practiceId = practiceId;
        this.ownerUserId = ownerUserId;
        this.sessionId = sessionId;
        this.saleOpenAt = saleOpenAt;
        this.expiresAt = expiresAt;
        this.applied = applied;
    }

    public String practiceId() {
        return practiceId;
    }

    public long ownerUserId() {
        return ownerUserId;
    }

    public long sessionId() {
        return sessionId;
    }

    public boolean active() {
        return !done && !stopped;
    }

    void recordConfirmed(List<Long> seatIds) {
        seatIds.forEach(id -> confirmedSeats.merge(id, 1, Integer::sum));
    }

    PracticeStatusResponse snapshot(Instant now) {
        Status status;
        if (!now.isBefore(expiresAt)) {
            status = Status.EXPIRED;
        } else if (done || stopped) {
            status = Status.FINISHED;
        } else if (now.isBefore(saleOpenAt)) {
            status = Status.COUNTDOWN;
        } else {
            status = Status.RUNNING;
        }
        long soldOutAt = soldOutAtMillis.get();
        boolean soldOut = soldOutAt >= 0;
        int duplicates =
                confirmedSeats.values().stream().mapToInt(count -> count - 1).sum();
        return new PracticeStatusResponse(
                practiceId,
                sessionId,
                status,
                saleOpenAt,
                expiresAt,
                new PracticeStatusResponse.Bots(applied.bots(), entered.get(), admitted.get(), finished.get()),
                new PracticeStatusResponse.Holds(attempts.get(), succeeded.get(), conflicts.get()),
                new PracticeStatusResponse.Orders(confirmed.get(), failed.get()),
                soldOut,
                soldOut ? Math.max(0, soldOutAt - saleOpenAt.toEpochMilli()) : null,
                seats.size(),
                confirmedSeats.size(),
                duplicates);
    }
}
