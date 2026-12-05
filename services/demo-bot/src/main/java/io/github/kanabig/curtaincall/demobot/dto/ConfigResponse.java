package io.github.kanabig.curtaincall.demobot.dto;

public record ConfigResponse(int maxBots, int maxCountdownSeconds, int retentionMinutes, Applied defaults) {}
