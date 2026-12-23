package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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

/** [RND-1~3] 상태 머신 저장소: 동시에 한 라운드만, 전이는 한 번만, 재시작 뒤 정리. 엔진 스케줄러는 끈다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
class RoundRepositoryTests {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("round.enabled", () -> "false");
        registry.add("round.gateway-url", GATEWAY::url);
        registry.add("round.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("round.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
    }

    static final FakeGateway GATEWAY = newGateway();

    private static FakeGateway newGateway() {
        try {
            return new FakeGateway(30);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
    }

    @Autowired
    RoundRepository rounds;

    @Autowired
    RoundProperties properties;

    @Autowired
    ScaleProperties scales;

    @Autowired
    LayoutCatalog layouts;

    @Autowired
    RoundSessions sessions;

    @Autowired
    BotSwarm swarm;

    @Autowired
    LobbyService lobbyService;

    @Autowired
    LobbyRepository lobbyRepository;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM round");
        jdbc.update("DELETE FROM lobby_participant");
    }

    @AfterEach
    void removeParticipants() {
        // DB 컨테이너를 같이 쓴다. 참가자가 남으면 다음 클래스의 엔진이 준비 전에 라운드를 만든다
        jdbc.update("DELETE FROM lobby_participant");
        jdbc.update("DELETE FROM round");
    }

    private <T> List<T> concurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("동시에 대기실을 열어도 끝나지 않은 라운드는 하나만 생긴다")
    void onlyOneActiveRound() throws Exception {
        List<Optional<Round>> results = concurrently(16, () -> rounds.createWaiting(Scale.SMALL, 30_000));

        assertThat(results.stream().filter(Optional::isPresent)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round", Integer.class))
                .isEqualTo(1);

        // 끝나면 다음 라운드를 만들 수 있다
        Round first = rounds.findActive(Scale.SMALL).orElseThrow();
        assertThat(rounds.end(first.id(), Phase.WAITING, "COMPLETED")).isTrue();
        assertThat(rounds.createWaiting(Scale.SMALL, 30_000)).isPresent();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round", Integer.class))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("같은 전이를 동시에 여러 번 불러도 한 번만 반영된다")
    void transitionAppliesOnce() throws Exception {
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();

        List<Boolean> results = concurrently(16, () -> rounds.transition(round.id(), Phase.WAITING, Phase.OPEN, 1_000));

        assertThat(results.stream().filter(applied -> applied)).hasSize(1);
        assertThat(rounds.find(round.id()).orElseThrow().phase()).isEqualTo(Phase.OPEN);
        // 이미 지난 단계에서 다시 부르면 무시된다
        assertThat(rounds.transition(round.id(), Phase.WAITING, Phase.OPEN, 1_000))
                .isFalse();
    }

    private final List<Object> published = new java.util.concurrent.CopyOnWriteArrayList<>();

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
                published::add,
                new SimpleMeterRegistry());
    }

    @Test
    @DisplayName("재시작 뒤 이미 열린 라운드는 결과로 정리되고(ABORTED) 회차를 닫으며, 끝난 뒤 다음 대기실이 열린다")
    void restartCleansOpenRound() {
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();
        assertThat(rounds.attachSession(round.id(), 99)).isTrue();
        assertThat(rounds.transitionToOpen(round.id(), 60_000)).isTrue();
        int closesBefore = GATEWAY.closes.get();

        restarted().tick();

        Round after = rounds.find(round.id()).orElseThrow();
        assertThat(after.phase()).isEqualTo(Phase.RESULT);
        assertThat(after.outcome()).isEqualTo("ABORTED");
        assertThat(GATEWAY.closes.get()).isEqualTo(closesBefore + 1);

        // 결과 시간이 지나면 끝나고, 그다음 tick이 다음 대기실을 연다
        jdbc.update(
                "UPDATE round SET phase_ends_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                round.id());
        lobbyRepository.join(1, Scale.SMALL);
        RoundEngine engine = restarted();
        engine.tick();
        assertThat(rounds.find(round.id()).orElseThrow().phase()).isEqualTo(Phase.ENDED);
        // 정리 잡이 이 이벤트로 바로 돈다
        assertThat(published).containsExactly(new io.github.kanabig.curtaincall.round.service.RoundEnded(round.id()));
        engine.tick();
        assertThat(rounds.findActive(Scale.SMALL)).hasValueSatisfying(next -> {
            assertThat(next.id()).isNotEqualTo(round.id());
            assertThat(next.phase()).isEqualTo(Phase.WAITING);
        });
    }

    @Test
    @DisplayName("재시작 때 오픈까지 시간이 남은 대기실은 봇을 다시 띄워 이어 간다")
    void restartResumesWaitingRound() {
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();
        assertThat(rounds.attachSession(round.id(), 99)).isTrue();

        restarted().tick();

        assertThat(rounds.find(round.id()).orElseThrow().phase()).isEqualTo(Phase.WAITING);
        assertThat(GATEWAY.paths).anyMatch(path -> path.contains("seat-map"));
    }

    @Test
    @DisplayName("재시작 때 이미 오픈 시각이 지난 대기실은 정리한다")
    void restartAbortsLateWaitingRound() {
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();
        assertThat(rounds.attachSession(round.id(), 99)).isTrue();
        jdbc.update(
                "UPDATE round SET phase_ends_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)),"
                        + " sale_open_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                round.id());

        restarted().tick();

        assertThat(rounds.find(round.id()).orElseThrow().outcome()).isEqualTo("ABORTED");
    }

    @Test
    @DisplayName("생성 응답을 잃으면 저장해 둔 키로 다시 요청해 회차 하나가 라운드에 연결된다(재시작해도 같다)")
    void retriesCreationWithSameKey() {
        lobbyRepository.join(1, Scale.SMALL);
        Round round = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow();
        int keysBefore = GATEWAY.createKeys.size();
        int createdBefore = GATEWAY.createRequests.size();
        GATEWAY.sessionsByKey.clear();
        GATEWAY.dropCreateResponses.set(1);

        restarted().tick();

        Round lost = rounds.find(round.id()).orElseThrow();
        assertThat(lost.phase()).isEqualTo(Phase.WAITING);
        assertThat(lost.sessionId()).isNull();
        assertThat(lost.sessionKey()).isNotNull();

        restarted().tick();

        assertThat(rounds.find(round.id()).orElseThrow().sessionId()).isEqualTo(FakeGateway.SESSION_ID);
        assertThat(GATEWAY.createKeys.subList(keysBefore, GATEWAY.createKeys.size()))
                .containsExactly(lost.sessionKey(), lost.sessionKey());
        assertThat(GATEWAY.createRequests).hasSize(createdBefore + 1);
    }
}
