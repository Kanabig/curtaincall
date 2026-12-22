package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.round.config.CleanupProperties;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import io.github.kanabig.curtaincall.round.service.RoundCleaner;
import io.github.kanabig.curtaincall.round.service.RoundEnded;
import io.github.kanabig.curtaincall.round.service.RoundEngine;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** [RND-8] 끝난 라운드의 회차 정리. 엔진·정리 스케줄러는 꺼 두고 직접 부른다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
class RoundCleanerTests {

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
        registry.add("round.enabled", () -> "true");
        registry.add("round.gateway-url", GATEWAY::url);
        // 테스트 클래스가 DB를 공유한다. 선준비를 켜 두면 다른 테스트의 계정 수 검증이 어긋난다
        registry.add("round.bot.warmup-concurrency", () -> "0");
        registry.add("round.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("round.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
        registry.add("round.cleanup.keep", () -> "2");
        registry.add("round.result.retain", () -> "10");
        registry.add("round.cleanup.interval", () -> "1h");
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
    }

    @Autowired
    RoundCleaner cleaner;

    @Autowired
    RoundRepository rounds;

    @Autowired
    RoundProperties roundProperties;

    /** 스케줄된 tick이 라운드를 만들지 않게 막는다. 여기서는 라운드 행을 직접 만든다. */
    @MockitoBean
    RoundEngine engine;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    ThreadPoolTaskScheduler taskScheduler;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM round_summary");
        jdbc.update("DELETE FROM round");
        GATEWAY.deletedSessions.clear();
        GATEWAY.deleteStatus = 204;
        GATEWAY.deleteDelayMillis = 0;
        GATEWAY.sessionsByKey.clear();
    }

    /** 같은 컨테이너를 쓰는 다른 테스트 클래스가 남은 라운드를 자기 것으로 세지 않게 비운다. */
    @AfterEach
    void drop() {
        jdbc.update("DELETE FROM round_summary");
        jdbc.update("DELETE FROM round");
    }

    /** 끝난 라운드 하나를 만든다. 결과 집계가 있으면 summary 행도 둔다. */
    private long endedRound(long sessionId, boolean summary, String endedAgo) {
        jdbc.update("UPDATE round SET active_slot = NULL WHERE active_slot = 1");
        long id = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow().id();
        rounds.attachSession(id, sessionId);
        jdbc.update(
                "UPDATE round SET phase = 'ENDED', active_slot = NULL, outcome = 'COMPLETED',"
                        + " ended_at = TIMESTAMPADD(" + endedAgo + ", CURRENT_TIMESTAMP(6)) WHERE id = ?",
                id);
        if (summary) {
            jdbc.update(
                    "INSERT INTO round_summary (round_id, session_id, outcome, sale_open_at, user_count, bot_count,"
                            + " confirmed_count, refunded_count, cancelled_count, missed_count, reaction_json,"
                            + " top_json) VALUES (?, ?, 'COMPLETED', NOW(6), 1, 1, 1, 0, 0, 0, '{}', '[]')",
                    id,
                    sessionId);
        }
        return id;
    }

    /** 회차를 만들지 못하고 끝난 라운드(FAILED). */
    private long failedRoundWithoutSession() {
        jdbc.update("UPDATE round SET active_slot = NULL WHERE active_slot = 1");
        long id = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow().id();
        jdbc.update(
                "UPDATE round SET phase = 'ENDED', active_slot = NULL, outcome = 'FAILED',"
                        + " ended_at = CURRENT_TIMESTAMP(6) WHERE id = ?",
                id);
        return id;
    }

    /** 생성 요청은 보냈지만 회차 ID를 받지 못하고 실패한 라운드. 오픈 시각은 {@code openedAgo}만큼 지났다. */
    private long failedRoundWithKey(String key, String openedAgo) {
        long id = failedRoundWithoutSession();
        jdbc.update(
                "UPDATE round SET session_key = ?, sale_open_at = TIMESTAMPADD(" + openedAgo
                        + ", CURRENT_TIMESTAMP(6)) WHERE id = ?",
                key,
                id);
        return id;
    }

    private boolean exists(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM round WHERE id = ?", Integer.class, id) == 1;
    }

    private boolean cleaned(long id) {
        return jdbc.queryForObject("SELECT session_cleaned_at IS NOT NULL FROM round WHERE id = ?", Boolean.class, id);
    }

    @Test
    @DisplayName("집계 유예가 결과 집계 기간보다 짧으면 기동 시 거절한다")
    void rejectsGraceShorterThanCollectWindow() {
        CleanupProperties tooShort = new CleanupProperties(true, 5, Duration.ofSeconds(30), 3, Duration.ofMinutes(30));

        assertThatThrownBy(() -> new RoundCleaner(null, tooShort, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("결과 보존 개수가 남길 회차 수보다 작으면 기동 시 거절한다(남긴 회차를 찾을 라운드 행이 먼저 사라진다)")
    void rejectsRetainBelowKeep() {
        CleanupProperties wide = new CleanupProperties(true, 11, Duration.ofSeconds(30), 3, Duration.ofHours(1));

        assertThatThrownBy(() -> new RoundCleaner(roundProperties, wide, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("남길 라운드 수가 1보다 작으면 기동 시 거절한다(진행 중인 라운드의 회차를 지울 수 있다)")
    void rejectsKeepBelowOne() {
        CleanupProperties none = new CleanupProperties(true, 0, Duration.ofSeconds(30), 3, Duration.ofHours(1));

        assertThatThrownBy(() -> new RoundCleaner(null, none, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("최근 2개 라운드는 남기고 결과가 있는 오래된 라운드의 회차만 지운다. 다시 불러도 두 번 지우지 않는다")
    void deletesOldRoundsKeepingRecent() {
        long r1 = endedRound(101, true, "HOUR, -3");
        long r2 = endedRound(102, true, "HOUR, -2");
        long r3 = endedRound(103, true, "HOUR, -1");
        long r4 = endedRound(104, true, "MINUTE, -5");

        assertThat(cleaner.cleanOnce()).isEqualTo(2);

        assertThat(GATEWAY.deletedSessions).containsExactly(101L, 102L);
        assertThat(cleaned(r1)).isTrue();
        assertThat(cleaned(r2)).isTrue();
        assertThat(cleaned(r3)).isFalse();
        assertThat(cleaned(r4)).isFalse();
        assertThat(cleaner.cleanOnce()).isZero();
        assertThat(GATEWAY.deletedSessions).hasSize(2);
        // 라운드 행과 결과는 남는다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round", Integer.class))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round_summary", Integer.class))
                .isEqualTo(4);
    }

    @Test
    @DisplayName("결과를 아직 모으는 중인 라운드는 지우지 않고, 집계 유예가 지나면 지운다")
    void waitsForResultCollection() {
        long r1 = endedRound(201, false, "MINUTE, -10");
        endedRound(202, true, "MINUTE, -5");
        endedRound(203, true, "MINUTE, -4");

        assertThat(cleaner.cleanOnce()).isZero();
        assertThat(cleaned(r1)).isFalse();

        jdbc.update("UPDATE round SET ended_at = TIMESTAMPADD(HOUR, -2, CURRENT_TIMESTAMP(6)) WHERE id = ?", r1);

        assertThat(cleaner.cleanOnce()).isEqualTo(1);
        assertThat(cleaned(r1)).isTrue();
    }

    @Test
    @DisplayName("삭제 호출이 거절되면 표시하지 않아 다음 주기에 다시 하고, 이미 없는 회차(404)는 지운 것으로 본다")
    void retriesAfterFailure() {
        long r1 = endedRound(301, true, "HOUR, -3");
        endedRound(302, true, "HOUR, -2");
        endedRound(303, true, "HOUR, -1");

        GATEWAY.deleteStatus = 503;
        assertThat(cleaner.cleanOnce()).isZero();
        assertThat(cleaned(r1)).isFalse();

        GATEWAY.deleteStatus = 404;
        assertThat(cleaner.cleanOnce()).isEqualTo(1);
        assertThat(cleaned(r1)).isTrue();
    }

    @Test
    @DisplayName("닫기가 끝나지 않아 삭제가 409면 닫기를 다시 부르고 다음 주기에 지운다")
    void reclosesWhenNotClosed() {
        long r1 = endedRound(311, true, "HOUR, -3");
        endedRound(312, true, "HOUR, -2");
        endedRound(313, true, "HOUR, -1");
        int before = GATEWAY.closes.get();

        GATEWAY.deleteStatus = 409;
        assertThat(cleaner.cleanOnce()).isZero();
        assertThat(cleaned(r1)).isFalse();
        assertThat(GATEWAY.closes.get()).isEqualTo(before + 1);

        GATEWAY.deleteStatus = 204;
        assertThat(cleaner.cleanOnce()).isEqualTo(1);
        assertThat(cleaned(r1)).isTrue();
    }

    @Test
    @DisplayName("대기실이 짧아 오픈이 코앞이어도 정리는 돈다. 끝난 라운드 중 최근 것과 진행 중인 라운드의 회차는 건드리지 않는다")
    void cleansDuringShortWaiting() {
        long old = endedRound(401, true, "HOUR, -3");
        long recent = endedRound(402, true, "HOUR, -2");
        endedRound(403, true, "HOUR, -1");
        long active = rounds.createWaiting(Scale.SMALL, 1_000).orElseThrow().id();
        rounds.attachSession(active, 404);

        assertThat(cleaner.cleanOnce()).as("오픈까지 1초").isEqualTo(1);

        assertThat(cleaned(old)).isTrue();
        assertThat(cleaned(recent)).isFalse();
        assertThat(GATEWAY.deletedSessions).containsExactly(401L);
    }

    @Test
    @DisplayName("오픈한 라운드가 있어도 정리는 돌고 진행 중인 라운드의 회차는 지우지 않는다")
    void cleansDuringOpen() {
        endedRound(411, true, "HOUR, -3");
        endedRound(412, true, "HOUR, -2");
        endedRound(413, true, "HOUR, -1");
        long active = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow().id();
        rounds.attachSession(active, 414);
        assertThat(rounds.transition(active, Phase.WAITING, Phase.OPEN, 60_000)).isTrue();

        assertThat(cleaner.cleanOnce()).as("오픈 단계").isEqualTo(1);

        assertThat(GATEWAY.deletedSessions).containsExactly(411L).doesNotContain(414L);
    }

    @Test
    @DisplayName("라운드 종료 이벤트를 받으면 주기를 기다리지 않고 정리한다(주기는 1시간으로 막아 둠)")
    void roundEndedTriggersCleanup() {
        long r1 = endedRound(501, true, "HOUR, -3");
        endedRound(502, true, "HOUR, -2");
        endedRound(503, true, "HOUR, -1");

        events.publishEvent(new RoundEnded(503));

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(cleaned(r1)).isTrue());
        assertThat(GATEWAY.deletedSessions).containsExactly(501L);
    }

    @Test
    @DisplayName("진행 중인 라운드는 남길 개수에 세지 않는다. 다음 대기실이 열려도 대상이 늘지 않고, 라운드가 끝나는 순간 대상이 생겨 종료 이벤트가 바로 정리한다")
    void targetAppearsWhenRoundEnds() {
        long r1 = endedRound(701, true, "HOUR, -3");
        endedRound(702, true, "HOUR, -2");
        long active = rounds.createWaiting(Scale.SMALL, 30_000).orElseThrow().id();
        rounds.attachSession(active, 703);

        assertThat(cleaner.cleanOnce()).as("다음 라운드가 대기실을 열었다").isZero();
        assertThat(cleaned(r1)).isFalse();

        jdbc.update(
                "UPDATE round SET phase = 'ENDED', active_slot = NULL, outcome = 'COMPLETED',"
                        + " ended_at = CURRENT_TIMESTAMP(6) WHERE id = ?",
                active);
        jdbc.update(
                "INSERT INTO round_summary (round_id, session_id, outcome, sale_open_at, user_count, bot_count,"
                        + " confirmed_count, refunded_count, cancelled_count, missed_count, reaction_json,"
                        + " top_json) VALUES (?, 703, 'COMPLETED', NOW(6), 1, 1, 1, 0, 0, 0, '{}', '[]')",
                active);
        events.publishEvent(new RoundEnded(active));

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(cleaned(r1)).isTrue());
        assertThat(GATEWAY.deletedSessions).containsExactly(701L);
    }

    @Test
    @DisplayName("보존 개수 밖의 오래된 라운드 행은 지운다. 회차를 아직 못 지운 라운드와 최근 라운드는 남긴다")
    void prunesOldRoundRows() {
        long failed = failedRoundWithoutSession();
        long stuck = endedRound(801, false, "MINUTE, -10");
        long r3 = endedRound(802, true, "HOUR, -6");
        long r4 = endedRound(803, true, "HOUR, -5");
        long r5 = endedRound(804, true, "HOUR, -4");
        long r6 = endedRound(805, true, "HOUR, -3");
        long r7 = endedRound(806, true, "HOUR, -2");

        // 801은 결과 집계를 기다리는 중이라 회차를 못 지운다. 802~804는 최근 2개(keep) 밖이라 회차를 지운다
        assertThat(cleaner.cleanOnce()).isEqualTo(3);
        assertThat(rounds.deleteOld(3, 1000)).isEqualTo(3);

        assertThat(cleaned(stuck)).isFalse();
        assertThat(exists(failed)).as("회차 없이 끝난 오래된 라운드").isFalse();
        assertThat(exists(stuck)).as("회차를 아직 못 지운 오래된 라운드").isTrue();
        assertThat(exists(r3)).as("회차를 지운 오래된 라운드").isFalse();
        assertThat(exists(r4)).as("보존 개수 밖, 회차를 지움").isFalse();
        assertThat(exists(r5)).as("보존 개수 안(최근 3개)").isTrue();
        assertThat(exists(r6)).isTrue();
        assertThat(exists(r7)).isTrue();
    }

    @Test
    @DisplayName("정리를 돌리면 결과 보존 개수(10)를 넘은 오래된 라운드 행도 함께 지운다")
    void cleanOncePrunesRows() {
        long[] ids = new long[12];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = endedRound(900 + i, true, "HOUR, -" + (20 - i));
        }

        // keep 2 밖의 오래된 3개(batch)가 회차를 지운 뒤, 최근 10개 밖인 2개의 행이 사라진다
        assertThat(cleaner.cleanOnce()).isEqualTo(3);

        assertThat(exists(ids[0])).isFalse();
        assertThat(exists(ids[1])).isFalse();
        assertThat(exists(ids[2])).as("회차는 지웠지만 최근 10개 안").isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM round", Integer.class))
                .isEqualTo(10);
    }

    @Test
    @DisplayName("정리의 삭제 호출이 느려도 tick 스케줄러는 막히지 않는다")
    void slowCleanupDoesNotBlockTick() {
        endedRound(601, true, "HOUR, -3");
        endedRound(602, true, "HOUR, -2");
        endedRound(603, true, "HOUR, -1");
        GATEWAY.deleteDelayMillis = 3_000;

        events.publishEvent(new RoundEnded(603));
        await().atMost(Duration.ofSeconds(2))
                .untilAsserted(() -> assertThat(GATEWAY.deletedSessions).isEmpty());
        // 정리 스레드가 삭제 응답을 기다리는 동안 tick 스레드에 일을 맡긴다
        CompletableFuture<String> ran = new CompletableFuture<>();
        long start = System.nanoTime();
        taskScheduler.execute(() -> ran.complete(Thread.currentThread().getName()));

        assertThat(ran).succeedsWithin(Duration.ofMillis(1_000)).asString().startsWith("round-tick-");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        // 정리는 아직 응답을 기다리는 중이다
        assertThat(GATEWAY.deletedSessions).isEmpty();
        await().atMost(Duration.ofSeconds(8))
                .untilAsserted(() -> assertThat(GATEWAY.deletedSessions).containsExactly(601L));
    }

    @Test
    @DisplayName("회차 ID 없이 끝난 라운드는 생성 키로 회차를 찾아 지운다. 삭제가 409면 닫고 다음 주기에 지운다")
    void deletesSessionFoundByKey() {
        long id = failedRoundWithKey("key-orphan", "MINUTE, -1");
        GATEWAY.sessionsByKey.put("key-orphan", 601L);
        int closesBefore = GATEWAY.closes.get();
        GATEWAY.deleteStatus = 409;

        assertThat(cleaner.cleanOnce()).isZero();
        assertThat(cleaned(id)).isFalse();
        assertThat(GATEWAY.closes.get()).isEqualTo(closesBefore + 1);

        GATEWAY.deleteStatus = 204;
        assertThat(cleaner.cleanOnce()).isEqualTo(1);

        assertThat(cleaned(id)).isTrue();
        assertThat(GATEWAY.deletedSessions).containsExactly(601L);
        assertThat(GATEWAY.sessionsByKey).isEmpty();
    }

    @Test
    @DisplayName("키의 회차가 없으면 정리 완료로 표시한다. 늦은 생성 요청이 닿을 수 있는 동안은 대상이 아니다")
    void marksCleanedWhenKeyHasNoSession() {
        long early = failedRoundWithKey("key-early", "SECOND, 0");
        long none = failedRoundWithKey("key-none", "MINUTE, -1");

        assertThat(cleaner.cleanOnce()).isEqualTo(1);

        assertThat(cleaned(none)).isTrue();
        assertThat(cleaned(early)).isFalse();
        assertThat(GATEWAY.deletedSessions).isEmpty();
    }

    @Test
    @DisplayName("키만 있고 아직 정리하지 못한 라운드 행은 보존 개수를 넘어도 남긴다")
    void keepsRowsUntilSessionFound() {
        long pending = failedRoundWithKey("key-pending", "MINUTE, -1");
        endedRound(821, true, "HOUR, -2");

        rounds.deleteOld(1, 1000);

        assertThat(exists(pending)).isTrue();
    }

    @Test
    @DisplayName("다시 모을 결과가 남은 라운드의 회차는 지우지 않고, 재집계 제한 시간이 지나면 지운다")
    void waitsForRecollection() {
        long pending = endedRound(901, true, "MINUTE, -10");
        long expired = endedRound(902, true, "MINUTE, -30");
        jdbc.update("UPDATE round_summary SET recollect_at = CURRENT_TIMESTAMP(6)");
        for (long session = 903; session <= 904; session++) {
            endedRound(session, true, "MINUTE, -1");
        }

        cleaner.cleanOnce();

        assertThat(cleaned(pending)).isFalse();
        assertThat(cleaned(expired)).isTrue();

        jdbc.update("UPDATE round_summary SET recollect_at = NULL WHERE round_id = ?", pending);
        cleaner.cleanOnce();
        assertThat(cleaned(pending)).isTrue();
    }
}
