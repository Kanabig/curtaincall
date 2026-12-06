package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.round.config.CleanupProperties;
import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import io.github.kanabig.curtaincall.round.service.RoundCleaner;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.io.IOException;
import java.time.Duration;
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
        registry.add("round.performance-id", () -> "0");
        registry.add("round.gateway-url", GATEWAY::url);
        registry.add("round.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("round.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
        registry.add("round.cleanup.keep", () -> "2");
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
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM round_summary");
        jdbc.update("DELETE FROM round");
        GATEWAY.deletedSessions.clear();
        GATEWAY.deleteStatus = 204;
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
        long id = rounds.createWaiting(30_000).orElseThrow().id();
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

    private boolean cleaned(long id) {
        return jdbc.queryForObject("SELECT session_cleaned_at IS NOT NULL FROM round WHERE id = ?", Boolean.class, id);
    }

    @Test
    @DisplayName("집계 유예가 결과 집계 기간보다 짧으면 기동 시 거절한다")
    void rejectsGraceShorterThanCollectWindow() {
        CleanupProperties tooShort = new CleanupProperties(
                true, 5, Duration.ofSeconds(30), 3, Duration.ofSeconds(10), Duration.ofMinutes(30));

        assertThatThrownBy(() -> new RoundCleaner(null, tooShort, null, null))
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
    @DisplayName("오픈한 라운드가 있으면 하지 않는다. 대기실이어도 오픈이 임박했으면 하지 않는다")
    void staysQuietDuringOpen() {
        long old = endedRound(401, true, "HOUR, -3");
        endedRound(402, true, "HOUR, -2");
        endedRound(403, true, "HOUR, -1");

        long active = rounds.createWaiting(5_000).orElseThrow().id();
        assertThat(cleaner.cleanOnce()).as("오픈까지 5초").isZero();

        jdbc.update(
                "UPDATE round SET sale_open_at = TIMESTAMPADD(MINUTE, 1, CURRENT_TIMESTAMP(6)) WHERE id = ?", active);
        rounds.attachSession(active, 404);
        assertThat(rounds.transition(active, Phase.WAITING, Phase.OPEN, 60_000)).isTrue();
        assertThat(cleaner.cleanOnce()).as("오픈 단계").isZero();
        assertThat(cleaned(old)).isFalse();

        jdbc.update("UPDATE round SET phase = 'WAITING' WHERE id = ?", active);
        assertThat(cleaner.cleanOnce()).as("대기실, 오픈까지 1분").isEqualTo(2);
    }
}
