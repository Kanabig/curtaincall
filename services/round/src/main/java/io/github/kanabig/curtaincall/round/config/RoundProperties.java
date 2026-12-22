package io.github.kanabig.curtaincall.round.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 크기와 무관한 {@code round.*} 설정. 서비스 규칙의 표시값과 봇 행동 규칙을 둔다. 크기마다 다른 값은 {@link ScaleProperties}에 있다. 관리자 계정은 라운드 회차를 만들 때만 쓴다.
 */
@ConfigurationProperties("round")
public record RoundProperties(
        @DefaultValue("http://gateway:8080") String gatewayUrl,
        @DefaultValue("") String adminEmail,
        @DefaultValue("") String adminPassword,
        @DefaultValue("true") boolean enabled,
        @DefaultValue Rules rules,
        @DefaultValue("48h") Duration showOffset,
        @DefaultValue("5s") Duration createRetryDelay,
        @DefaultValue("3s") Duration minLead,
        @DefaultValue Bot bot,
        @DefaultValue Lobby lobby,
        @DefaultValue Result result) {

    /**
     * 모든 크기에 공통인 서비스 규칙. 화면에 보여 주는 값이라 reservation·queue 설정과 같게 맞춰 둔다(compose의 라운드 시간 프로필). 봇이 한 번에 잡는 좌석 수도 {@code maxTickets}를 따른다.
     *
     * @param maxTickets 1인 회차당 최대 매수
     * @param holdTtl 좌석 점유 시간
     * @param entryTtl 입장 후 제한 시간(입장 토큰 TTL)
     * @param minHoldRemaining 결제를 시작하려면 점유가 이만큼 남아 있어야 한다(reservation order.min-hold-remaining)
     * @param idleReclaim 점유 없이 활동이 이만큼 없으면 입장 자리를 회수한다(queue idle-reclaim-after). 0이면 회수하지 않는다
     */
    public record Rules(
            @DefaultValue("4") int maxTickets,
            @DefaultValue("5m") Duration holdTtl,
            @DefaultValue("10m") Duration entryTtl,
            @DefaultValue("30s") Duration minHoldRemaining,
            @DefaultValue("6m") Duration idleReclaim) {}

    /**
     * 대기실 참가 규칙. 참가 확인이 {@code participantTtl} 안에 있었던 사용자만 참가자로 센다.
     *
     * @param participantTtl 마지막 참가 확인 뒤 이 시간이 지나면 떠난 것으로 본다. 화면의 확인 주기(10초)보다 충분히 길게 둔다
     * @param retention 이 시간 넘게 확인이 없는 참가 기록은 지운다
     */
    public record Lobby(
            @DefaultValue("30s") Duration participantTtl,
            @DefaultValue("1h") Duration retention) {}

    /**
     * 라운드 결과 집계. 기록은 reservation·queue의 내부 조회 API에서 모은다. 결과 단계에 들어가 {@code collectDelay}가 지나면 한 번 모으고, 실패하면 {@code collectRetryInterval} 간격으로 집계 기간 안에서 다시 한다. 결제 중인 참가자가 남으면 {@code recollectInterval}마다 다시 모으고,
     * 라운드가 끝난 지 {@code recollectWindow}가 지나면 멈춘다. 이 기간은 reservation의 결제 포기 시간(15분)보다 길어야 한다.
     */
    public record Result(
            @DefaultValue("http://reservation:8084") String reservationUrl,
            @DefaultValue("http://queue:8083") String queueUrl,
            @DefaultValue("3s") Duration collectDelay,
            @DefaultValue("100") int retain,
            @DefaultValue("10s") Duration collectRetryInterval,
            @DefaultValue("10s") Duration recollectInterval,
            @DefaultValue("20m") Duration recollectWindow) {}

    /**
     * 봇 한 명의 행동 규칙.
     *
     * @param reactionMedian 봇 반응 간격 분포의 중앙값. 봇마다 생성될 때 로그정규 분포에서 한 번 뽑는다
     * @param reactionSigma 로그 척도의 표준편차. 클수록 느린 봇과 빠른 봇의 차이가 벌어진다
     * @param reactionMin 뽑은 값의 하한
     * @param reactionMax 뽑은 값의 상한
     * @param maxHoldAttempts 점유 시도 상한. 풀린 좌석을 다시 노릴 여유
     * @param latePayRate 점유 뒤 점유가 끝날 즈음에 결제를 시작하는 봇의 비율
     * @param cancelRate 확정한 주문을 취소표 구간에 취소하는 봇의 비율
     * @param warmupConcurrency 기동 직후 봇 계정을 미리 준비하는 동시 수. 0이면 선준비를 하지 않는다. user의 BCrypt 부하를 보며 정한다
     * @param warmupMaxWait 선준비를 기다리는 상한. 넘으면 준비가 덜 돼도 대기실을 열고 선준비를 포기한다
     * @param latePayRemaining 늦게 결제하는 봇이 점유 만료 몇 초 전에 결제를 시작할지. 결제 시작 최소 잔여 시간보다 크고 승인 지연보다 작아야 승인 중에 점유가 만료된다
     */
    public record Bot(
            @DefaultValue("0.2") double abandonRate,
            @DefaultValue("30") int maxHoldAttempts,
            @DefaultValue("8") int prepareConcurrency,
            @DefaultValue("600ms") Duration reactionMedian,
            @DefaultValue("0.7") double reactionSigma,
            @DefaultValue("100ms") Duration reactionMin,
            @DefaultValue("4s") Duration reactionMax,
            @DefaultValue("0.15") double latePayRate,
            @DefaultValue("2500ms") Duration latePayRemaining,
            @DefaultValue("0.3") double cancelRate,
            @DefaultValue("tok_approve") String cardToken,
            @DefaultValue("16") int warmupConcurrency,
            @DefaultValue("5m") Duration warmupMaxWait) {}
}
