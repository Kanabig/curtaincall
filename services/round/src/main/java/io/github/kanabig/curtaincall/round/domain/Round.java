package io.github.kanabig.curtaincall.round.domain;

import java.time.Instant;

/** round 행. 시각은 모두 UTC. */
public record Round(
        long id,
        Scale scale,
        Phase phase,
        Instant phaseEndsAt,
        Instant saleOpenAt,
        Long sessionId,
        String outcome,
        Instant soldOutAt,
        ReactionProfile reaction,
        String sessionKey) {}
