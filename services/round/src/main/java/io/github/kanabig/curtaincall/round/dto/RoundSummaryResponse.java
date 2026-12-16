package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import io.github.kanabig.curtaincall.round.domain.RoundSummary;
import io.github.kanabig.curtaincall.round.domain.Scale;
import java.time.Instant;
import java.util.List;

/** 라운드 요약. 참가자는 "참가자 N"으로만 보이고, 요청한 사용자의 항목만 {@code me}가 true다. */
public record RoundSummaryResponse(
        long roundId,
        Scale scale,
        String outcome,
        Instant saleOpenAt,
        Long soldOutMillis,
        int userCount,
        int botCount,
        Counts results,
        ReactionProfile botReaction,
        List<Top> top) {

    public record Counts(int confirmed, int refunded, int cancelled, int missed, int inProgress) {}

    public record Top(String label, boolean bot, boolean me, long confirmedAfterMillis) {}

    public static RoundSummaryResponse from(RoundSummary s, long viewerId) {
        List<Top> top = s.top().stream()
                .map(t ->
                        new Top("참가자 " + t.participantNo(), t.bot(), t.userId() == viewerId, t.confirmedAfterMillis()))
                .toList();
        return new RoundSummaryResponse(
                s.roundId(),
                s.scale(),
                s.outcome(),
                s.saleOpenAt(),
                s.soldOutMillis(),
                s.userCount(),
                s.botCount(),
                new Counts(
                        s.confirmedCount(),
                        s.refundedCount(),
                        s.cancelledCount(),
                        s.missedCount(),
                        s.inProgressCount()),
                s.reaction(),
                top);
    }
}
