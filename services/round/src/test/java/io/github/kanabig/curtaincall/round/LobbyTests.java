package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.repository.LobbyRepository;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import io.github.kanabig.curtaincall.round.service.BotSwarm;
import io.github.kanabig.curtaincall.round.service.LayoutCatalog;
import io.github.kanabig.curtaincall.round.service.LobbyService;
import io.github.kanabig.curtaincall.round.service.RoundEngine;
import io.github.kanabig.curtaincall.round.service.RoundSessions;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** [RND-4] 대기실 참가·참가 확인, 유휴 정지·재개, 참가자 수에 맞춘 봇 수. 엔진 스케줄러는 끄고 tick을 직접 부른다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
class LobbyTests {

    static final FakeGateway GATEWAY = newGateway();

    private static FakeGateway newGateway() {
        try {
            return new FakeGateway(30);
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
        registry.add("round.scales.small.bots", () -> "20");
        registry.add("round.bot.reaction-median", () -> "150ms");
        registry.add("round.min-lead", () -> "1s");
        registry.add("round.scales.small.phases.waiting", () -> "3s");
        registry.add("round.scales.small.phases.open", () -> "20s");
        registry.add("round.scales.small.phases.sold-out", () -> "1s");
        registry.add("round.scales.small.phases.release", () -> "1s");
        registry.add("round.scales.small.phases.result", () -> "1s");
        registry.add("round.lobby.participant-ttl", () -> "30s");
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RoundRepository rounds;

    @Autowired
    LobbyRepository lobbyRepository;

    @Autowired
    LobbyService lobbyService;

    @Autowired
    RoundSessions sessions;

    @Autowired
    BotSwarm swarm;

    @Autowired
    RoundProperties properties;

    @Autowired
    ScaleProperties scales;

    @Autowired
    LayoutCatalog layouts;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM round");
        jdbc.update("DELETE FROM lobby_participant");
        GATEWAY.enteredUsers.clear();
        GATEWAY.createRequests.clear();
    }

    @AfterEach
    void removeParticipants() {
        // DB 컨테이너를 같이 쓴다. 참가자가 남으면 다음 클래스의 엔진이 준비 전에 라운드를 만든다
        jdbc.update("DELETE FROM lobby_participant");
        jdbc.update("DELETE FROM round");
    }

    private RoundEngine engine() {
        return engine(bots -> true);
    }

    private RoundEngine engine(io.github.kanabig.curtaincall.round.service.StartGate gate) {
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
                gate,
                Clock.systemUTC(),
                event -> {},
                new SimpleMeterRegistry());
    }

    private void join(long userId) throws Exception {
        mvc.perform(post("/api/v1/rounds/lobby/join").header("X-User-Id", userId))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("한 사람이 여러 번 참가 요청해도 한 번만 센다")
    void joinCountsOnce() throws Exception {
        join(7);
        join(7);
        mvc.perform(post("/api/v1/rounds/lobby/join").header("X-User-Id", 7))
                .andExpect(jsonPath("$.participants").value(1));
        mvc.perform(post("/api/v1/rounds/lobby/join").header("X-User-Id", 8))
                .andExpect(jsonPath("$.participants").value(2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lobby_participant", Integer.class))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("참가하지 않은 사용자의 참가 확인은 409, 참가한 사용자는 확인 시각이 갱신된다")
    void heartbeat() throws Exception {
        mvc.perform(post("/api/v1/rounds/lobby/heartbeat").header("X-User-Id", 9))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_JOINED"));

        join(9);
        jdbc.update("UPDATE lobby_participant SET last_seen_at = TIMESTAMPADD(SECOND, -20, CURRENT_TIMESTAMP(6))");
        Object before = jdbc.queryForObject("SELECT last_seen_at FROM lobby_participant", Object.class);
        mvc.perform(post("/api/v1/rounds/lobby/heartbeat").header("X-User-Id", 9))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.participants").value(1));
        Object after = jdbc.queryForObject("SELECT last_seen_at FROM lobby_participant", Object.class);
        assertThat(after).isNotEqualTo(before);
    }

    @Test
    @DisplayName("참가 확인이 만료되면 참가자로 세지 않는다")
    void expiredParticipantIsNotCounted() throws Exception {
        join(1);
        join(2);
        jdbc.update("UPDATE lobby_participant SET last_seen_at = TIMESTAMPADD(SECOND, -31, CURRENT_TIMESTAMP(6))"
                + " WHERE user_id = 1");
        assertThat(lobbyService.participants(Scale.SMALL)).isEqualTo(1);
    }

    @Test
    @DisplayName("참가자가 0명이면 대기실을 열지 않고 유휴로 멈춘다")
    void idleWithoutParticipants() throws Exception {
        RoundEngine engine = engine();
        engine.tick();
        engine.tick();

        assertThat(rounds.findActive(Scale.SMALL)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round", Integer.class))
                .isZero();
        assertThat(GATEWAY.createRequests).isEmpty();
        mvc.perform(post("/api/v1/rounds/lobby/join").header("X-User-Id", 3))
                .andExpect(jsonPath("$.idle").value(true));
    }

    @Test
    @DisplayName("봇 계정 준비가 덜 끝났으면 참가자가 있어도 대기실을 열지 않고, 준비되면 연다")
    void waitsForBotAccounts() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean ready = new java.util.concurrent.atomic.AtomicBoolean();
        RoundEngine engine = engine(bots -> ready.get());
        join(5);

        engine.tick();
        engine.tick();
        assertThat(rounds.findActive(Scale.SMALL)).isEmpty();
        assertThat(GATEWAY.createRequests).isEmpty();

        ready.set(true);
        engine.tick();
        assertThat(rounds.findActive(Scale.SMALL)).isPresent();
    }

    @Test
    @DisplayName("결과가 끝날 때 참가자가 없으면 멈추고, 첫 참가 요청이 오면 대기실이 다시 열린다")
    void stopsAfterResultAndResumesOnJoin() throws Exception {
        join(1);
        RoundEngine engine = engine();
        engine.tick();
        long first = rounds.findActive(Scale.SMALL).orElseThrow().id();

        // 참가자가 떠났고 라운드가 결과 단계를 마친다
        jdbc.update("DELETE FROM lobby_participant");
        jdbc.update(
                "UPDATE round SET phase = 'RESULT', outcome = 'COMPLETED',"
                        + " phase_ends_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                first);
        engine.tick();
        assertThat(rounds.find(first).orElseThrow().phase()).isEqualTo(Phase.ENDED);
        engine.tick();
        assertThat(rounds.findActive(Scale.SMALL)).isEmpty();

        join(2);
        engine.tick();
        assertThat(rounds.findActive(Scale.SMALL)).hasValueSatisfying(next -> {
            assertThat(next.id()).isNotEqualTo(first);
            assertThat(next.phase()).isEqualTo(Phase.WAITING);
        });
        mvc.perform(post("/api/v1/rounds/lobby/heartbeat").header("X-User-Id", 2))
                .andExpect(jsonPath("$.idle").value(false))
                .andExpect(jsonPath("$.phase").value("WAITING"));
    }

    @Test
    @DisplayName("대기실 응답에 서버 시각, 봇 수, 회차, 규칙이 있고 규모를 생략하면 SMALL이다")
    void lobbyResponseCarriesClockBotsSessionAndRules() throws Exception {
        join(1);
        join(2);
        RoundEngine engine = engine();
        engine.tick();
        mvc.perform(post("/api/v1/rounds/lobby/heartbeat").header("X-User-Id", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scale").value("SMALL"))
                .andExpect(jsonPath("$.phase").value("WAITING"))
                .andExpect(jsonPath("$.sessionId").isNumber())
                .andExpect(jsonPath("$.serverTime").isString())
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.bots").value(18))
                .andExpect(jsonPath("$.rules.seats").value(30))
                .andExpect(jsonPath("$.rules.maxTickets").value(4))
                .andExpect(jsonPath("$.rules.holdTtlSeconds").value(300))
                .andExpect(jsonPath("$.rules.idleReclaimSeconds").value(360))
                .andExpect(jsonPath("$.rules.entryTtlSeconds").value(600))
                .andExpect(jsonPath("$.rules.minHoldRemainingSeconds").value(30));
        mvc.perform(post("/api/v1/rounds/lobby/join?scale=HUGE").header("X-User-Id", 1))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("크기마다 대기실과 라운드가 따로 열리고, 참가자 수도 크기별로 센다")
    void scalesRunSeparately() throws Exception {
        join(1);
        mvc.perform(post("/api/v1/rounds/lobby/join?scale=MEDIUM").header("X-User-Id", 1))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/rounds/lobby/join?scale=MEDIUM").header("X-User-Id", 2))
                .andExpect(status().isOk());
        engine().tick();

        Round small = rounds.findActive(Scale.SMALL).orElseThrow();
        Round medium = rounds.findActive(Scale.MEDIUM).orElseThrow();
        assertThat(small.id()).isNotEqualTo(medium.id());
        assertThat(rounds.findActive(Scale.LARGE)).isEmpty();
        assertThat(lobbyService.participants(Scale.SMALL)).isEqualTo(1);
        assertThat(lobbyService.participants(Scale.MEDIUM)).isEqualTo(2);
        mvc.perform(post("/api/v1/rounds/lobby/heartbeat?scale=LARGE").header("X-User-Id", 1))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("라운드 목록은 인증 헤더 없이 부르고 열린 라운드가 없으면 IDLE 항목이 온다")
    void roundListIsPublicAndShowsIdle() throws Exception {
        mvc.perform(get("/api/v1/rounds"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serverTime").isString())
                .andExpect(jsonPath("$.rounds.length()").value(3))
                .andExpect(jsonPath("$.rounds[1].scale").value("MEDIUM"))
                .andExpect(jsonPath("$.rounds[2].scale").value("LARGE"))
                .andExpect(jsonPath("$.rounds[0].scale").value("SMALL"))
                .andExpect(jsonPath("$.rounds[0].phase").value("IDLE"))
                .andExpect(jsonPath("$.rounds[0].opensInSeconds").doesNotExist())
                .andExpect(jsonPath("$.rounds[0].bots").value(0))
                .andExpect(jsonPath("$.rounds[0].seats").isNumber());
    }

    @Test
    @DisplayName("대기 중인 라운드는 오픈까지 남은 초와 인원을 보여 주고 사용자 식별 정보는 없다")
    void roundListShowsWaitingRound() throws Exception {
        // serverTime의 소수 자리(최대 9)와 겹치지 않도록 10자리 ID를 쓴다
        join(4_100_000_041L);
        engine().tick();
        String body = mvc.perform(get("/api/v1/rounds"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rounds[0].phase").value("WAITING"))
                .andExpect(jsonPath("$.rounds[0].opensInSeconds").isNumber())
                .andExpect(jsonPath("$.rounds[0].participants").value(1))
                .andExpect(jsonPath("$.rounds[0].bots").value(19))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(body).doesNotContain("4100000041").doesNotContain("userId");
    }

    @ParameterizedTest(name = "참가자 {0}명이면 봇 {1}명이 뛴다 (목표 경쟁자 20명)")
    @CsvSource({"0,20", "5,15", "19,1", "25,0"})
    @DisplayName("봇 수는 목표 경쟁자 수에서 대기실이 끝날 때의 참가자 수를 뺀 값이다")
    void botsShrinkWithParticipants(int participants, int expectedBots) throws Exception {
        // 라운드는 참가자 1명으로 연다. 대기실이 끝나기 전에 참가자 수를 맞춘다
        join(1000);
        RoundEngine engine = engine();
        engine.tick();
        jdbc.update("DELETE FROM lobby_participant");
        for (int i = 0; i < participants; i++) {
            lobbyRepository.join(i + 1, Scale.SMALL);
        }

        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> {
                    engine.tick();
                    return rounds.findActive(Scale.SMALL)
                            .map(r -> r.phase() != Phase.WAITING)
                            .orElse(false);
                });
        if (expectedBots > 0) {
            await().atMost(Duration.ofSeconds(15)).until(() -> GATEWAY.enteredUsers.size() >= expectedBots);
        }
        Thread.sleep(1500);
        assertThat(GATEWAY.enteredUsers).hasSize(expectedBots);
        // 정리: 라운드를 마무리해 다음 케이스에 봇이 남지 않게 한다
        jdbc.update("UPDATE round SET phase_ends_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6))");
        for (int i = 0; i < 4; i++) {
            engine.tick();
        }
    }
}
