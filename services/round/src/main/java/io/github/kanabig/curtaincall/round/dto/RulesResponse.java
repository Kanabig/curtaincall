package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.config.ScaleProperties.Rules;

/** 화면에 보여 줄 라운드 규칙. 값은 라운드 설정에서 읽는다. */
public record RulesResponse(
        long holdTtlSeconds, long entryTtlSeconds, long minHoldRemainingSeconds, int seats, int maxTickets) {

    public static RulesResponse of(Rules rules) {
        return new RulesResponse(
                rules.holdTtl().toSeconds(),
                rules.entryTtl().toSeconds(),
                rules.minHoldRemaining().toSeconds(),
                rules.seats(),
                rules.maxTickets());
    }
}
