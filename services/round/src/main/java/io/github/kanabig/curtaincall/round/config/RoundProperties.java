package io.github.kanabig.curtaincall.round.config;

import io.github.kanabig.curtaincall.round.dto.Reaction;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code round.*} 설정. 라운드 순환 주기(대기실, 오픈 최대 길이, 매진 뒤 단계, 결과)와 봇 규칙. 관리자 계정은 라운드 회차를 만들 때만 쓴다.
 */
@ConfigurationProperties("round")
public record RoundProperties(
        @DefaultValue("http://gateway:8080") String gatewayUrl,
        @DefaultValue("") String adminEmail,
        @DefaultValue("") String adminPassword,
        @DefaultValue("true") boolean enabled,
        @DefaultValue("0") long performanceId,
        @DefaultValue Phases phases,
        // 목표 경쟁자 수. 대기실이 끝날 때 봇 수 = max(0, bots - 참가 사용자 수)
        @DefaultValue("50") int bots,
        @DefaultValue("NORMAL") Reaction reaction,
        @DefaultValue("30") int admissionPerSecond,
        @DefaultValue("200") int maxActiveUsers,
        @DefaultValue("48h") Duration showOffset,
        @DefaultValue("5s") Duration createRetryDelay,
        @DefaultValue("3s") Duration minLead,
        @DefaultValue Bot bot,
        @DefaultValue Lobby lobby) {

    /** 단계별 길이. 오픈은 매진되지 않아도 이 길이를 넘으면 끝난다. */
    public record Phases(
            @DefaultValue("30s") Duration waiting,
            @DefaultValue("120s") Duration open,
            @DefaultValue("5s") Duration soldOut,
            @DefaultValue("20s") Duration release,
            @DefaultValue("20s") Duration result) {}

    /**
     * 대기실 참가 규칙. 참가 확인이 {@code participantTtl} 안에 있었던 사용자만 참가자로 센다.
     *
     * @param participantTtl 마지막 참가 확인 뒤 이 시간이 지나면 떠난 것으로 본다. 화면의 확인 주기(10초)보다 충분히 길게 둔다
     * @param retention 이 시간 넘게 확인이 없는 참가 기록은 지운다
     */
    public record Lobby(
            @DefaultValue("30s") Duration participantTtl,
            @DefaultValue("1h") Duration retention) {}

    /** 봇 한 명의 행동 규칙. */
    public record Bot(
            @DefaultValue("0.2") double abandonRate,
            @DefaultValue("10") int maxHoldAttempts,
            @DefaultValue("8") int prepareConcurrency,
            @DefaultValue("3") int maxRunMinutes,
            @DefaultValue("tok_approve") String cardToken) {}
}
