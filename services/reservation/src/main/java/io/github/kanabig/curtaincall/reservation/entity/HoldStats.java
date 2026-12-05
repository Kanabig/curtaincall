package io.github.kanabig.curtaincall.reservation.entity;

import java.time.Instant;

/** 사용자 한 명의 회차별 점유 시도 집계. 충돌은 다른 사용자가 이미 잡은 경우, 한도 초과는 1인 한도에 걸린 경우다. */
public record HoldStats(
        long sessionId,
        long userId,
        int attempts,
        int successes,
        int conflicts,
        int limitExceeded,
        Instant firstAttemptAt,
        Instant firstSuccessAt) {}
