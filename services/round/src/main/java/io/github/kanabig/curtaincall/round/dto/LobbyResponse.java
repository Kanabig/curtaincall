package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.service.LobbyService.Status;
import java.time.Instant;

/**
 * 대기실 응답. 유휴이거나 라운드를 아직 만들지 않았으면 round 필드가 null이다.
 *
 * @param idle 열린 라운드가 없다. 참가했다면 곧 대기실이 열린다
 */
public record LobbyResponse(
        boolean idle, Long roundId, String phase, Instant phaseEndsAt, Instant saleOpenAt, int participants) {

    public static LobbyResponse of(Status status) {
        if (status.idle()) {
            return new LobbyResponse(true, null, null, null, null, status.participants());
        }
        var round = status.round();
        return new LobbyResponse(
                false,
                round.id(),
                round.phase().name(),
                round.phaseEndsAt(),
                round.saleOpenAt(),
                status.participants());
    }
}
