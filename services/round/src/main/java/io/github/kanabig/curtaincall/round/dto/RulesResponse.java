package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.config.RoundProperties.Rules;

/** 화면에 보여 줄 라운드 규칙. 좌석 수는 좌석 템플릿, 나머지는 라운드 설정에서 읽는다. */
public record RulesResponse(
        long holdTtlSeconds,
        long entryTtlSeconds,
        long minHoldRemainingSeconds,
        long idleReclaimSeconds,
        int seats,
        int maxTickets) {

    public static RulesResponse of(Rules rules, int seats) {
        return new RulesResponse(
                rules.holdTtl().toSeconds(),
                rules.entryTtl().toSeconds(),
                rules.minHoldRemaining().toSeconds(),
                rules.idleReclaim().toSeconds(),
                seats,
                rules.maxTickets());
    }
}
