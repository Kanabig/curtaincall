package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import java.time.Instant;

/**
 * 대기실 응답. 유휴이거나 라운드를 아직 만들지 않았으면 round 필드(roundId, phase, phaseEndsAt, saleOpenAt, sessionId)가 null이다.
 *
 * @param idle 열린 라운드가 없다. 참가했다면 곧 대기실이 열린다
 * @param serverTime 응답을 만든 서버 시각. 화면이 카운트다운 기준 시계를 맞추는 데 쓴다
 * @param bots 이번 라운드 봇 수. 대기실에서는 목표 경쟁자 수에서 참가자 수를 뺀 값이고, 오픈한 뒤에는 정해진 값이다
 * @param sessionId 라운드 회차. 회차를 아직 만들지 못했으면 null이다
 */
public record LobbyResponse(
        Scale scale,
        boolean idle,
        Long roundId,
        String phase,
        Instant phaseEndsAt,
        Instant saleOpenAt,
        Long sessionId,
        int participants,
        int bots,
        Instant serverTime,
        RulesResponse rules) {

    public static LobbyResponse of(
            Scale scale, Round round, int participants, int bots, Instant serverTime, RulesResponse rules) {
        if (round == null) {
            return new LobbyResponse(scale, true, null, null, null, null, null, participants, bots, serverTime, rules);
        }
        return new LobbyResponse(
                scale,
                false,
                round.id(),
                round.phase().name(),
                round.phaseEndsAt(),
                round.saleOpenAt(),
                round.sessionId(),
                participants,
                bots,
                serverTime,
                rules);
    }
}
