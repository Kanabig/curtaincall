package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** [RND-1~3] 봇이 0명이어도(참가자가 목표 수 이상) 오픈이 유지되는지 본다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
@Timeout(value = 3, unit = java.util.concurrent.TimeUnit.MINUTES)
class RoundOpenWithoutBotsTests {

    static final FakeGateway GATEWAY = newGateway();

    private static FakeGateway newGateway() {
        try {
            return new FakeGateway(30);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final FakeInternals INTERNALS = newInternals();

    private static FakeInternals newInternals() {
        try {
            return new FakeInternals();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("round.gateway-url", GATEWAY::url);
        // 테스트 클래스가 DB를 공유한다. 선준비를 켜 두면 다른 테스트의 계정 수 검증이 어긋난다
        registry.add("round.bot.warmup-concurrency", () -> "0");
        registry.add("round.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("round.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
        registry.add("round.result.reservation-url", INTERNALS::url);
        registry.add("round.result.queue-url", INTERNALS::url);
        registry.add("round.result.collect-delay", () -> "0s");
        registry.add("round.scales.small.bots", () -> "0");
        registry.add("round.bot.reaction-median", () -> "150ms");
        registry.add("round.min-lead", () -> "1s");
        registry.add("round.scales.small.phases.waiting", () -> "3s");
        registry.add("round.scales.small.phases.open", () -> "8s");
        registry.add("round.scales.small.phases.sold-out", () -> "1s");
        registry.add("round.scales.small.phases.release", () -> "1s");
        registry.add("round.scales.small.phases.result", () -> "1s");
        registry.add("round.tick-millis", () -> "100");
        registry.add("round.lobby.participant-ttl", () -> "10m");
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
        INTERNALS.close();
    }

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void participantPresent() {
        // 참가자가 있어야 순환한다
        jdbc.update("INSERT INTO lobby_participant (user_id) VALUES (1)"
                + " ON DUPLICATE KEY UPDATE last_seen_at = CURRENT_TIMESTAMP(6)");
    }

    @AfterEach
    void removeParticipants() {
        // DB 컨테이너를 같이 쓴다. 참가자가 남으면 다음 클래스의 엔진이 준비 전에 라운드를 만든다
        jdbc.update("DELETE FROM lobby_participant");
        jdbc.update("DELETE FROM round");
    }

    @Test
    @DisplayName("봇이 0명이어도 오픈이 구간 끝까지 유지되고, 구간이 끝나면 COMPLETED로 닫힌다")
    void openHoldsWithoutBots() {
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> count("OPEN") == 1);
        // 오픈 구간(8s)의 절반 동안 계속 OPEN이다
        long until = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < until) {
            assertThat(count("OPEN")).isEqualTo(1);
            sleep(100);
        }
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        jdbc.queryForObject("SELECT COUNT(*) FROM round WHERE outcome = 'COMPLETED'", Integer.class)
                                >= 1);
    }

    private int count(String phase) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM round WHERE phase = ?", Integer.class, phase);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
