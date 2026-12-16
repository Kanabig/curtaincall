package io.github.kanabig.curtaincall.round.domain;

import java.time.Instant;
import java.util.List;

/** 라운드 요약. 사용자 수·봇 수·결과 분포·매진까지 시간·봇 반응 속도 분포와 먼저 확정한 참가자 목록. */
public record RoundSummary(
        long roundId,
        Scale scale,
        long sessionId,
        String outcome,
        Instant saleOpenAt,
        Long soldOutMillis,
        int userCount,
        int botCount,
        int confirmedCount,
        int refundedCount,
        int cancelledCount,
        int missedCount,
        int inProgressCount,
        ReactionProfile reaction,
        List<TopEntry> top) {

    /** 먼저 확정한 참가자. {@code confirmedAfterMillis}는 판매 오픈부터 확정까지다. */
    public record TopEntry(int participantNo, long userId, boolean bot, long confirmedAfterMillis) {}
}
