package io.github.kanabig.curtaincall.demobot.config;

import io.github.kanabig.curtaincall.demobot.dto.Reaction;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code demo-bot.*} 설정. 상한({@code max-*})을 넘는 요청은 거절하지 않고 상한으로 줄인다. 관리자 계정은 연습 회차를 만들 때만 쓴다.
 */
@ConfigurationProperties("demo-bot")
public record DemoBotProperties(
        @DefaultValue("http://gateway:8080") String gatewayUrl,
        @DefaultValue("") String adminEmail,
        @DefaultValue("") String adminPassword,
        @DefaultValue("300") int maxBots,
        @DefaultValue("500") int maxSeats,
        @DefaultValue("120") int maxCountdownSeconds,
        @DefaultValue("1") int maxConcurrentPractices,
        @DefaultValue("60") int retentionMinutes,
        @DefaultValue Defaults defaults,
        @DefaultValue("30") int admissionPerSecond,
        @DefaultValue("200") int maxActiveUsers,
        @DefaultValue Bot bot) {

    public record Defaults(
            @DefaultValue("100") int bots,
            @DefaultValue("200") int seats,
            @DefaultValue("30") int countdownSeconds,
            @DefaultValue("NORMAL") Reaction reaction) {}

    /** 봇 한 명의 행동 규칙. */
    public record Bot(
            @DefaultValue("0.2") double abandonRate,
            @DefaultValue("10") int maxHoldAttempts,
            @DefaultValue("8") int prepareConcurrency,
            @DefaultValue("15") int maxRunMinutes,
            @DefaultValue("tok_approve") String cardToken) {}
}
