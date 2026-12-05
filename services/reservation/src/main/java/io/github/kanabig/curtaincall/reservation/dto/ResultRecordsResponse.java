package io.github.kanabig.curtaincall.reservation.dto;

import io.github.kanabig.curtaincall.reservation.entity.HoldStats;
import java.time.Instant;
import java.util.List;

/** [RSV-12] 회차 하나의 결과용 기록. 사용자별 점유 시도 집계와 주문별 상태 이력. 시각은 서버 시각이다. */
public record ResultRecordsResponse(long sessionId, List<UserHold> holds, List<OrderRecord> orders) {

    public record UserHold(
            long userId,
            int attempts,
            int successes,
            int conflicts,
            int limitExceeded,
            Instant firstAttemptAt,
            Instant firstSuccessAt) {

        public static UserHold from(HoldStats s) {
            return new UserHold(
                    s.userId(),
                    s.attempts(),
                    s.successes(),
                    s.conflicts(),
                    s.limitExceeded(),
                    s.firstAttemptAt(),
                    s.firstSuccessAt());
        }
    }

    public record OrderRecord(String orderId, long userId, List<Transition> history) {}

    public record Transition(String status, Instant at) {}
}
