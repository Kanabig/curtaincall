package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.dto.MyResultResponse;
import io.github.kanabig.curtaincall.round.dto.RoundSummaryResponse;
import io.github.kanabig.curtaincall.round.repository.LobbyRepository;
import io.github.kanabig.curtaincall.round.repository.ResultRepository;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import io.github.kanabig.curtaincall.round.service.BotSwarm;
import io.github.kanabig.curtaincall.round.service.LayoutCatalog;
import io.github.kanabig.curtaincall.round.service.LobbyService;
import io.github.kanabig.curtaincall.round.service.ResultCollector;
import io.github.kanabig.curtaincall.round.service.RoundEngine;
import io.github.kanabig.curtaincall.round.service.RoundResultService;
import io.github.kanabig.curtaincall.round.service.RoundSessions;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** [RND-7] 서버 기록을 모아 저장하고 조회하는 흐름. reservation·queue는 내부 조회 가짜 서버가 대신한다. 엔진 스케줄러는 끈다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
class ResultCollectorTests {

    static final FakeGateway GATEWAY = gateway();
    static final FakeInternals INTERNALS = internals();

    private static FakeGateway gateway() {
        try {
            return new FakeGateway(30);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeInternals internals() {
        try {
            return new FakeInternals();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("round.enabled", () -> "false");
        registry.add("round.gateway-url", GATEWAY::url);
        registry.add("round.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("round.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
        registry.add("round.result.reservation-url", INTERNALS::url);
        registry.add("round.result.queue-url", INTERNALS::url);
        registry.add("round.result.collect-delay", () -> "0s");
        registry.add("round.result.retain", () -> "3");
        registry.add("round.cleanup.keep", () -> "3");
        registry.add("round.result.collect-retry-interval", () -> "0s");
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
        INTERNALS.close();
    }

    @Autowired
    RoundRepository rounds;

    @Autowired
    ResultRepository results;

    @Autowired
    ResultCollector collector;

    @Autowired
    RoundResultService service;

    @Autowired
    RoundProperties properties;

    @Autowired
    ScaleProperties scales;

    @Autowired
    LayoutCatalog layouts;

    @Autowired
    RoundSessions sessions;

    @Autowired
    LobbyService lobbyService;

    @Autowired
    LobbyRepository lobbyRepository;

    @Autowired
    BotSwarm swarm;

    @Autowired
    JdbcTemplate jdbc;

    /** 같은 DB를 쓰는 다음 테스트 클래스가 끝난 라운드를 세지 않도록 비운다. */
    @AfterEach
    void cleanAfter() {
        clean();
    }

    @BeforeEach
    void clean() {
        INTERNALS.failing = false;
        jdbc.update("DELETE FROM round");
        jdbc.update("DELETE FROM round_result");
        jdbc.update("DELETE FROM round_summary");
        jdbc.update("DELETE FROM bot_account");
    }

    /** 결과 단계(COMPLETED)의 라운드를 만든다. 오픈은 10초 전이었고 4초에 매진됐다고 둔다. */
    private Round resultRound(long sessionId) {
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();
        assertThat(rounds.attachSession(round.id(), sessionId)).isTrue();
        jdbc.update(
                "UPDATE round SET phase = 'RESULT', outcome = 'COMPLETED', sale_open_at = TIMESTAMPADD(SECOND, -10,"
                        + " CURRENT_TIMESTAMP(6)), sold_out_at = TIMESTAMPADD(SECOND, -6, CURRENT_TIMESTAMP(6)),"
                        + " phase_ends_at = TIMESTAMPADD(SECOND, 10, CURRENT_TIMESTAMP(6)),"
                        + " reaction_profile = '50,120,640,1900,3800' WHERE id = ?",
                round.id());
        return rounds.find(round.id()).orElseThrow();
    }

    private static String ts(Round round, long millisAfterOpen) {
        return round.saleOpenAt().plusMillis(millisAfterOpen).toString();
    }

    private void records(Round round, long userId, long botId) {
        results.recordBot(botId, 1);
        long session = round.sessionId();
        INTERNALS.queue(
                session,
                "[{\"userId\":%d,\"enteredAtMs\":%d,\"initialPosition\":2,\"admittedAtMs\":%d},{\"userId\":%d,\"enteredAtMs\":%d,\"initialPosition\":1,\"admittedAtMs\":%d}]"
                        .formatted(
                                userId,
                                round.saleOpenAt().minusMillis(300).toEpochMilli(),
                                round.saleOpenAt().plusMillis(120).toEpochMilli(),
                                botId,
                                round.saleOpenAt().minusMillis(900).toEpochMilli(),
                                round.saleOpenAt().plusMillis(40).toEpochMilli()));
        INTERNALS.reservation(
                session,
                ("{\"sessionId\":%d,\"holds\":[{\"userId\":%d,\"attempts\":4,\"successes\":1,\"conflicts\":3,"
                                + "\"limitExceeded\":0,\"firstAttemptAt\":\"%s\",\"firstSuccessAt\":\"%s\"}],"
                                + "\"orders\":[{\"orderId\":\"o-1\",\"userId\":%d,\"history\":[{\"status\":\"PENDING_PAYMENT\",\"at\":\"%s\"},"
                                + "{\"status\":\"PAYMENT_REQUESTED\",\"at\":\"%s\"},{\"status\":\"CONFIRMED\",\"at\":\"%s\"}]},"
                                + "{\"orderId\":\"o-2\",\"userId\":%d,\"history\":[{\"status\":\"PENDING_PAYMENT\",\"at\":\"%s\"},"
                                + "{\"status\":\"CONFIRMED\",\"at\":\"%s\"}]}]}")
                        .formatted(
                                session,
                                userId,
                                ts(round, 200),
                                ts(round, 650),
                                userId,
                                ts(round, 700),
                                ts(round, 800),
                                ts(round, 1_250),
                                botId,
                                ts(round, 100),
                                ts(round, 150)));
    }

    @Test
    @DisplayName("모은 결과가 서버 기록과 같고, 사용자는 봇과 구분돼 요약에만 봇이 센다")
    void collectsServerRecords() {
        Round round = resultRound(701);
        records(round, 2001, 2002);

        assertThat(collector.collect(round)).isTrue();

        MyResultResponse mine = service.mine(round.id(), 2001);
        assertThat(mine.outcome()).isEqualTo("CONFIRMED");
        assertThat(mine.queuePosition()).isEqualTo(2);
        assertThat(mine.holdAttempts()).isEqualTo(4);
        assertThat(mine.holdConflicts()).isEqualTo(3);
        assertThat(mine.paymentMillis()).isEqualTo(450);
        assertThat(mine.firstHoldAt()).isEqualTo(round.saleOpenAt().plusMillis(650));
        assertThat(mine.admittedAt().toEpochMilli())
                .isEqualTo(round.saleOpenAt().plusMillis(120).toEpochMilli());
        assertThat(mine.history())
                .extracting(MyResultResponse.Step::status)
                .containsExactly("PENDING_PAYMENT", "PAYMENT_REQUESTED", "CONFIRMED");
        // 봇은 사용자 결과 행이 없다
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM round_result WHERE round_id = ?", Integer.class, round.id()))
                .isEqualTo(1);

        RoundSummaryResponse summary = service.summary(round.id(), 2001);
        assertThat(summary.userCount()).isEqualTo(1);
        assertThat(summary.botCount()).isEqualTo(1);
        assertThat(summary.results().confirmed()).isEqualTo(2);
        assertThat(summary.soldOutMillis()).isBetween(3_900L, 4_100L);
        assertThat(summary.botReaction()).isEqualTo(new ReactionProfile(50, 120, 640, 1_900, 3_800));
        // 봇이 먼저 확정했고 내 항목만 me, 다른 참가자는 번호로만 보인다
        assertThat(summary.top()).extracting(RoundSummaryResponse.Top::label).containsExactly("참가자 1", "참가자 2");
        assertThat(summary.top()).extracting(RoundSummaryResponse.Top::me).containsExactly(false, true);
    }

    @Test
    @DisplayName("본인 결과만 조회된다")
    void onlyOwnResult() {
        Round round = resultRound(702);
        records(round, 2001, 2002);
        collector.collect(round);

        assertThatThrownBy(() -> service.mine(round.id(), 2002)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.mine(round.id(), 9999)).isInstanceOf(BusinessException.class);
        assertThat(service.mine(round.id(), 2001).label()).isEqualTo("참가자 2");
        // 요약에서 다른 사용자 입장의 me는 모두 false
        assertThat(service.summary(round.id(), 9999).top()).allMatch(top -> !top.me());
    }

    @Test
    @DisplayName("라운드 행이 정리돼도 결과는 남는다")
    void survivesRoundCleanup() {
        Round round = resultRound(703);
        records(round, 2001, 2002);
        collector.collect(round);

        jdbc.update("DELETE FROM round WHERE id = ?", round.id());

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("CONFIRMED");
        assertThat(service.summary(round.id(), 2001).userCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("참가자가 없는 라운드는 요약만 남는다")
    void summaryOnlyWithoutParticipants() {
        Round round = resultRound(704);

        assertThat(collector.collect(round)).isTrue();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round_result", Integer.class))
                .isZero();
        RoundSummaryResponse summary = service.summary(round.id(), 1);
        assertThat(summary.userCount()).isZero();
        assertThat(summary.top()).isEmpty();
    }

    @Test
    @DisplayName("다시 모아도 같은 결과가 한 번만 남고, 보존 개수를 넘으면 오래된 결과부터 지운다")
    void idempotentAndRetention() {
        Round first = resultRound(705);
        records(first, 2001, 2002);
        collector.collect(first);
        collector.collect(first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round_result", Integer.class))
                .isEqualTo(1);

        jdbc.update("UPDATE round SET phase = 'ENDED', active_slot = NULL, ended_at = CURRENT_TIMESTAMP(6)");
        Round[] later = new Round[3];
        for (int i = 0; i < 3; i++) {
            Round r = resultRound(710 + i);
            collector.collect(r);
            jdbc.update("UPDATE round SET phase = 'ENDED', active_slot = NULL, ended_at = CURRENT_TIMESTAMP(6)");
            later[i] = r;
        }

        // retain=3: 첫 라운드의 요약과 결과가 지워졌다
        assertThatThrownBy(() -> service.summary(first.id(), 1)).isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round_summary", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round_result", Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("재시작으로 봇 집계를 잃은 결과 단계 라운드도 서버 기록만으로 모은다")
    void collectsAfterRestart() {
        Round round = resultRound(706);
        records(round, 2001, 2002);

        collector.collectPending();

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("CONFIRMED");
        assertThat(rounds.find(round.id()).orElseThrow().phase()).isEqualTo(Phase.RESULT);
    }

    @Test
    @DisplayName("5번 넘게 실패한 뒤에도 조회가 복구되면 결과가 저장된다")
    void retriesUntilRecovered() {
        Round round = resultRound(708);
        records(round, 2001, 2002);

        INTERNALS.failing = true;
        for (int i = 0; i < 7; i++) {
            collector.collectPending();
        }
        assertThat(results.findSummary(round.id())).isEmpty();

        INTERNALS.failing = false;
        collector.collectPending();

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("CONFIRMED");
    }

    @Test
    @DisplayName("다시 조회할 시각이 되기 전에는 실패한 라운드를 조회하지 않는다")
    void waitsForRetryTime() {
        Round round = resultRound(760);
        records(round, 2001, 2002);
        rounds.countCollectAttempt(round.id(), Duration.ofMinutes(1));
        int calls = INTERNALS.calls.get();

        collector.collectPending();
        assertThat(INTERNALS.calls.get()).isEqualTo(calls);

        jdbc.update(
                "UPDATE round SET collect_retry_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                round.id());
        collector.collectPending();

        assertThat(results.findSummary(round.id())).isPresent();
    }

    @Test
    @DisplayName("결과 집계 기간이 지난 라운드는 더 모으지 않는다")
    void stopsCollectingAfterWindow() {
        Round round = resultRound(709);
        records(round, 2001, 2002);
        endedAgo(round, 61);
        jdbc.update("UPDATE round SET outcome = 'COMPLETED' WHERE id = ?", round.id());

        collector.collectPending();

        assertThat(results.findSummary(round.id())).isEmpty();
    }

    @Test
    @DisplayName("한 라운드의 결과 조회가 막혀도 다른 라운드의 전이는 늦지 않는다")
    void hangingCollectDoesNotDelayTransitions() throws Exception {
        Round stuck = resultRound(710);
        Round due = rounds.createWaiting(Scale.MEDIUM, 30_000).orElseThrow();
        assertThat(rounds.attachSession(due.id(), 711)).isTrue();
        jdbc.update(
                "UPDATE round SET phase = 'SOLD_OUT', sale_open_at = CURRENT_TIMESTAMP(6),"
                        + " phase_ends_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                due.id());
        INTERNALS.hangingSession = stuck.sessionId();

        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var collecting = executor.submit(collector::collectPending);
            assertThat(INTERNALS.hanging.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isTrue();
            try {
                var ticking = executor.submit(restarted()::tick);
                ticking.get(3, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(rounds.find(due.id()).orElseThrow().phase()).isEqualTo(Phase.RELEASE);
            } finally {
                INTERNALS.release();
            }
            collecting.get();
        }
    }

    @Test
    @DisplayName("재시작 뒤 취소표 구간 라운드가 COMPLETED로 결과 단계에 들어가도 결과를 모은다")
    void collectsCompletedRoundAfterRestart() {
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();
        assertThat(rounds.attachSession(round.id(), 707)).isTrue();
        jdbc.update(
                "UPDATE round SET phase = 'RELEASE', sale_open_at = TIMESTAMPADD(SECOND, -10, CURRENT_TIMESTAMP(6)),"
                        + " phase_ends_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                round.id());
        Round current = rounds.find(round.id()).orElseThrow();
        records(current, 2001, 2002);

        RoundEngine restarted = restarted();
        restarted.tick();
        assertThat(rounds.find(round.id()).orElseThrow().outcome()).isEqualTo("COMPLETED");
        collector.collectPending();

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("CONFIRMED");
        assertThat(service.summary(round.id(), 2001).outcome()).isEqualTo("COMPLETED");
        assertThat(Instant.now()).isAfter(current.saleOpenAt());
    }

    /** 새로 뜬 프로세스처럼 봇 집계가 없는 엔진. */
    private RoundEngine restarted() {
        RoundProperties p = properties;
        RoundProperties live = new RoundProperties(
                p.gatewayUrl(),
                p.adminEmail(),
                p.adminPassword(),
                true,
                p.rules(),
                p.showOffset(),
                p.createRetryDelay(),
                p.minLead(),
                p.bot(),
                p.lobby(),
                p.result());
        return new RoundEngine(
                live,
                scales,
                layouts,
                rounds,
                sessions,
                lobbyService,
                lobbyRepository,
                swarm,
                bots -> true,
                Clock.systemUTC(),
                event -> {},
                new SimpleMeterRegistry());
    }

    /** 사용자 2001은 {@code status}까지 간 주문 하나, 봇 2002는 확정 주문 하나를 가진다. */
    private void payingRecords(Round round, String... statuses) {
        records(round, 2001, 2002);
        StringBuilder history =
                new StringBuilder("{\"status\":\"PAYMENT_REQUESTED\",\"at\":\"" + ts(round, 800) + "\"}");
        for (String status : statuses) {
            history.append(",{\"status\":\"")
                    .append(status)
                    .append("\",\"at\":\"")
                    .append(ts(round, 1_250))
                    .append("\"}");
        }
        INTERNALS.reservation(
                round.sessionId(),
                "{\"holds\":[],\"orders\":[{\"orderId\":\"o-1\",\"userId\":2001,\"history\":[" + history + "]}]}");
    }

    private void makeRecollectDue(Round round) {
        jdbc.update(
                "UPDATE round_summary SET recollect_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6))"
                        + " WHERE round_id = ? AND recollect_at IS NOT NULL",
                round.id());
    }

    private boolean recollectScheduled(Round round) {
        return jdbc.queryForObject(
                "SELECT recollect_at IS NOT NULL FROM round_summary WHERE round_id = ?", Boolean.class, round.id());
    }

    private void endedAgo(Round round, int minutes) {
        jdbc.update(
                "UPDATE round SET phase = 'ENDED', active_slot = NULL, ended_at = TIMESTAMPADD(MINUTE, ?,"
                        + " CURRENT_TIMESTAMP(6)) WHERE id = ?",
                -minutes,
                round.id());
    }

    @Test
    @DisplayName("집계 때 결제 중이던 주문이 확정되면 다시 모아 확정으로 바꾸고, 참가자 번호는 그대로다")
    void recollectsUntilConfirmed() {
        Round round = resultRound(750);
        payingRecords(round);
        collector.collect(round);
        String label = service.mine(round.id(), 2001).label();
        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("IN_PROGRESS");
        assertThat(service.summary(round.id(), 2001).results().inProgress()).isEqualTo(1);

        // 간격이 지나기 전에는 조회하지 않고, 라운드 tick 경로(collectPending)는 다시 모으지 않는다
        int calls = INTERNALS.calls.get();
        collector.recollectDue();
        makeRecollectDue(round);
        collector.collectPending();
        assertThat(INTERNALS.calls.get()).isEqualTo(calls);

        payingRecords(round, "CONFIRMED");
        collector.recollectDue();

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("CONFIRMED");
        assertThat(service.mine(round.id(), 2001).label()).isEqualTo(label);
        assertThat(service.summary(round.id(), 2001).results().inProgress()).isZero();
        assertThat(recollectScheduled(round)).isFalse();
        assertThat(jdbc.queryForObject("SELECT collect_attempts FROM round WHERE id = ?", Integer.class, round.id()))
                .isZero();
    }

    @Test
    @DisplayName("제한 시간을 넘기면 IN_PROGRESS로 남기고 더 모으지 않는다")
    void givesUpAfterWindow() {
        Round round = resultRound(751);
        payingRecords(round);
        collector.collect(round);
        endedAgo(round, 21);
        makeRecollectDue(round);

        collector.recollectDue();

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("IN_PROGRESS");
        assertThat(recollectScheduled(round)).isFalse();
    }

    @Test
    @DisplayName("다시 모으다 실패하면 시도 횟수를 쓰지 않고 다음 간격으로 미루며, 저장된 결과는 남는다")
    void recollectFailureIsPostponed() {
        Round round = resultRound(752);
        payingRecords(round);
        collector.collect(round);
        makeRecollectDue(round);
        INTERNALS.failing = true;

        collector.recollectDue();
        int calls = INTERNALS.calls.get();
        collector.recollectDue();

        assertThat(INTERNALS.calls.get()).isEqualTo(calls);
        assertThat(recollectScheduled(round)).isTrue();
        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.queryForObject("SELECT collect_attempts FROM round WHERE id = ?", Integer.class, round.id()))
                .isZero();
    }

    @Test
    @DisplayName("원본 기록이 지워져 참가자가 줄었으면 저장된 결과를 덮어쓰지 않는다")
    void keepsResultWhenRecordsAreGone() {
        Round round = resultRound(753);
        payingRecords(round);
        collector.collect(round);
        makeRecollectDue(round);
        INTERNALS.reservation(round.sessionId(), "{\"holds\":[],\"orders\":[]}");
        INTERNALS.queue(round.sessionId(), "[]");

        collector.recollectDue();

        assertThat(service.mine(round.id(), 2001).outcome()).isEqualTo("IN_PROGRESS");
        assertThat(recollectScheduled(round)).isFalse();
    }

    @Test
    @DisplayName("결과를 바꿔 쓰는 동안 조회는 빈 결과를 보지 않는다")
    void readersSeeResultWhileRewriting() throws Exception {
        Round round = resultRound(754);
        payingRecords(round);
        collector.collect(round);

        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var writer = executor.submit(() -> {
                for (int i = 0; i < 30; i++) {
                    collector.collect(round);
                }
            });
            while (!writer.isDone()) {
                assertThat(results.findResult(round.id(), 2001)).isPresent();
                assertThat(results.findSummary(round.id())).isPresent();
            }
            writer.get();
        }
    }
}
