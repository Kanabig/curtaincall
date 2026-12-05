package io.github.kanabig.curtaincall.round.domain;

import java.time.Instant;
import java.util.List;

/** 사용자 한 명의 라운드 결과. 시각은 모두 서버 기록이다. */
public record UserResult(
        long roundId,
        long userId,
        int participantNo,
        ResultOutcome outcome,
        Long queuePosition,
        Instant enteredAt,
        Instant admittedAt,
        Instant firstAttemptAt,
        Instant firstHoldAt,
        int holdAttempts,
        int holdConflicts,
        Long paymentMillis,
        List<HistoryEntry> history) {

    /** 주문 상태가 바뀐 기록. 주문 상태와 사용자 취소 상태가 같은 열에 시간순으로 들어온다. */
    public record HistoryEntry(String orderId, String status, Instant at) {}
}
