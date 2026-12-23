package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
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

/** [RND-1~3] 가짜 gateway를 상대로 사용자 개입 없이 라운드가 연속으로 순환하는지 본다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
@Timeout(value = 3, unit = java.util.concurrent.TimeUnit.MINUTES)
class RoundEngineTests {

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
        registry.add("round.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("round.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
        registry.add("round.result.reservation-url", INTERNALS::url);
        registry.add("round.result.queue-url", INTERNALS::url);
        registry.add("round.result.collect-delay", () -> "0s");
        registry.add("round.scales.small.bots", () -> "20");
        registry.add("round.bot.reaction-median", () -> "150ms");
        // 선준비는 끈다. 중형·대형 기본 봇 수만큼 계정이 만들어져 이 테스트의 계정 수 검증이 어긋난다
        registry.add("round.bot.warmup-concurrency", () -> "0");
        registry.add("round.min-lead", () -> "1s");
        registry.add("round.scales.small.phases.waiting", () -> "3s");
        registry.add("round.scales.small.phases.open", () -> "20s");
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
        // 다른 테스트가 남긴 봇 계정이 있으면 계정 수 검증이 어긋난다
        jdbc.update("DELETE FROM bot_account");
        // 참가자가 있어야 순환한다
        // 다른 테스트가 남긴 중형·대형 참가자가 있으면 그 라운드의 봇까지 만들어진다
        jdbc.update("DELETE FROM lobby_participant");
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
    @DisplayName("사용자 개입 없이 라운드가 연속 3회 순환하고, 동시에 두 라운드가 열리지 않으며 초과 판매가 없다")
    void cyclesWithoutIntervention() {
        AtomicInteger maxActive = new AtomicInteger();
        await().atMost(Duration.ofSeconds(150))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> {
                    Integer active = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM round WHERE active_slot IS NOT NULL", Integer.class);
                    maxActive.accumulateAndGet(active, Math::max);
                    Integer ended =
                            jdbc.queryForObject("SELECT COUNT(*) FROM round WHERE phase = 'ENDED'", Integer.class);
                    return ended >= 3;
                });

        assertThat(maxActive.get()).isLessThanOrEqualTo(1);
        List<String> outcomes =
                jdbc.queryForList("SELECT outcome FROM round WHERE phase = 'ENDED' ORDER BY id", String.class);
        assertThat(outcomes).hasSizeGreaterThanOrEqualTo(3).allMatch("COMPLETED"::equals);
        // 라운드마다 회차를 새로 만들고 끝나면 닫는다
        assertThat(GATEWAY.createRequests.size()).isGreaterThanOrEqualTo(3);
        var request = GATEWAY.createRequests.getFirst();
        assertThat(request.path("layoutKey").asString()).isEqualTo("SMALL@1");
        // 가격을 설정하지 않으면 템플릿의 모든 등급에 기본 가격을 붙인다
        assertThat(request.path("prices"))
                .extracting(price -> price.path("grade").asString() + "="
                        + price.path("price").asInt())
                .containsExactly("VIP=10000", "R=10000");
        assertThat(GATEWAY.closes.get()).isGreaterThanOrEqualTo(3);
        assertThat(GATEWAY.doubleSold.get()).isZero();
        // 봇 계정은 사용자 ID와 함께 남고(봇 20명과 매진 감시용 계정 0번), 끝난 라운드마다 결과 요약이 하나씩 저장된다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bot_account", Integer.class))
                .isEqualTo(21);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT COUNT(*) FROM round_summary s JOIN round r ON r.id = s.round_id WHERE r.phase = 'ENDED'",
                                Integer.class))
                        .isGreaterThanOrEqualTo(3));
        // gateway 공개 경로만 썼다
        assertThat(GATEWAY.paths).allMatch(path -> path.contains(" /api/v1/"));
    }
}
