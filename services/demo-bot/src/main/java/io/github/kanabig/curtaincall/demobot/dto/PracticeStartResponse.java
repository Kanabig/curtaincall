package io.github.kanabig.curtaincall.demobot.dto;

import java.time.Instant;

public record PracticeStartResponse(String practiceId, long sessionId, Instant saleOpenAt, Applied applied) {}
