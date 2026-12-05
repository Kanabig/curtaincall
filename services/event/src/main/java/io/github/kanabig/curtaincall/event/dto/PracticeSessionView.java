package io.github.kanabig.curtaincall.event.dto;

import java.util.List;

/** 연습 회차 생성 응답. 회차 payload와 같은 필드에 연습 정보를 덧붙인다. 이벤트 payload에는 연습 정보가 없다. */
public record PracticeSessionView(
        long sessionId,
        long performanceId,
        String venueId,
        String startAt,
        String saleOpenAt,
        List<SessionPayload.PriceItem> prices,
        int admissionPerSecond,
        int maxActiveUsers,
        SaleState status,
        Practice practice,
        Long replacedSessionId) {

    public record Practice(long ownerUserId, String expiresAt, int seatLimit) {}

    public static PracticeSessionView of(SessionPayload p, Practice practice, Long replacedSessionId) {
        return new PracticeSessionView(
                p.sessionId(),
                p.performanceId(),
                p.venueId(),
                p.startAt(),
                p.saleOpenAt(),
                p.prices(),
                p.admissionPerSecond(),
                p.maxActiveUsers(),
                p.status(),
                practice,
                replacedSessionId);
    }
}
