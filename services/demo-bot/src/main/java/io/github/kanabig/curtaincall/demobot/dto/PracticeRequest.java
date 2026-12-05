package io.github.kanabig.curtaincall.demobot.dto;

import jakarta.validation.constraints.Positive;

/** 값이 비면 기본값, 상한을 넘으면 상한으로 줄인다. 공연 ID만 필수. */
public record PracticeRequest(
        @Positive long performanceId, Integer bots, Integer seats, Integer countdownSeconds, Reaction reaction) {}
