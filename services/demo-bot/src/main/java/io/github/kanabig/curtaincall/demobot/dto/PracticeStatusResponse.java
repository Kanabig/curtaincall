package io.github.kanabig.curtaincall.demobot.dto;

import java.time.Instant;

public record PracticeStatusResponse(
        String practiceId,
        long sessionId,
        Status status,
        Instant saleOpenAt,
        Instant expiresAt,
        Bots bots,
        Holds holds,
        Orders orders,
        boolean soldOut,
        Long soldOutAfterMs,
        int seatsTotal,
        int seatsTakenByBots,
        int duplicateSeats) {

    public enum Status {
        COUNTDOWN,
        RUNNING,
        FINISHED,
        EXPIRED
    }

    public record Bots(int planned, int entered, int admitted, int finished) {}

    public record Holds(int attempts, int succeeded, int conflicts) {}

    public record Orders(int confirmed, int failed) {}
}
