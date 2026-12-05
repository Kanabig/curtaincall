package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.domain.UserResult;
import java.time.Instant;
import java.util.List;

/** 내 결과. 시각은 서버 기록이고 {@code history}는 주문 상태가 바뀐 순서대로다. */
public record MyResultResponse(
        long roundId,
        String label,
        String outcome,
        Long queuePosition,
        Instant enteredAt,
        Instant admittedAt,
        Instant firstAttemptAt,
        Instant firstHoldAt,
        int holdAttempts,
        int holdConflicts,
        Long paymentMillis,
        List<Step> history) {

    public record Step(String orderId, String status, Instant at) {}

    public static MyResultResponse from(UserResult r) {
        return new MyResultResponse(
                r.roundId(),
                "참가자 " + r.participantNo(),
                r.outcome().name(),
                r.queuePosition(),
                r.enteredAt(),
                r.admittedAt(),
                r.firstAttemptAt(),
                r.firstHoldAt(),
                r.holdAttempts(),
                r.holdConflicts(),
                r.paymentMillis(),
                r.history().stream()
                        .map(h -> new Step(h.orderId(), h.status(), h.at()))
                        .toList());
    }
}
