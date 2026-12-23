package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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
import tools.jackson.databind.JsonNode;

/** [RND-6] 매진 뒤 취소표 구간에 취소 봇이 좌석을 풀고, 매진 대기 봇이 입장해 다시 점유한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TestContainersConfig.class)
@Timeout(value = 2, unit = java.util.concurrent.TimeUnit.MINUTES)
class RoundReleaseTests {

    static final FakeGateway GATEWAY = newGateway();

    private static FakeGateway newGateway() {
        try {
            return new FakeGateway(8);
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
        registry.add("round.scales.small.bots", () -> "20");
        registry.add("round.bot.reaction-median", () -> "150ms");
        registry.add("round.bot.abandon-rate", () -> "0");
        registry.add("round.bot.late-pay-rate", () -> "0");
        registry.add("round.bot.cancel-rate", () -> "1");
        registry.add("round.min-lead", () -> "1s");
        registry.add("round.scales.small.phases.waiting", () -> "3s");
        registry.add("round.scales.small.phases.open", () -> "20s");
        registry.add("round.scales.small.phases.sold-out", () -> "1s");
        registry.add("round.scales.small.phases.release", () -> "8s");
        registry.add("round.scales.small.phases.result", () -> "1s");
        registry.add("round.tick-millis", () -> "100");
        registry.add("round.lobby.participant-ttl", () -> "10m");
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
    }

    @Autowired
    JdbcTemplate jdbc;

    @AfterEach
    void removeParticipants() {
        // DB 컨테이너를 같이 쓴다. 참가자가 남으면 다음 클래스의 엔진이 준비 전에 라운드를 만든다
        jdbc.update("DELETE FROM lobby_participant");
        jdbc.update("DELETE FROM round");
    }

    @Test
    @DisplayName("취소표 구간에 취소로 풀린 좌석에 매진 대기 봇이 입장해 점유하고, 초과 판매가 없으며, 시작 일시가 취소 기한을 넘지 않는다")
    void cancelledSeatsAreCaught() {
        jdbc.update("INSERT INTO lobby_participant (user_id) VALUES (1)"
                + " ON DUPLICATE KEY UPDATE last_seen_at = CURRENT_TIMESTAMP(6)");
        // 같은 DB를 쓰는 다른 테스트의 종료 라운드와 섞이지 않게, 취소와 재입장이 실제로 일어날 때까지 기다린다
        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofMillis(200))
                .until(() -> GATEWAY.cancels.get() > 0 && GATEWAY.admissionsAfterRelease.get() > 0);
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(200))
                .until(() -> GATEWAY.doubleSold.get() == 0
                        && jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM round WHERE phase = 'ENDED' AND outcome = 'COMPLETED'",
                                        Integer.class)
                                >= 1);
        assertThat(GATEWAY.doubleSold.get()).isZero();

        // 공연 시작일 0시(KST)가 취소 기한이다. 기한이 오픈 뒤 라운드 길이(오픈~취소표 구간) 이상 남아야 한다
        JsonNode request = GATEWAY.createRequests.getFirst();
        Instant saleOpenAt = Instant.parse(request.path("saleOpenAt").asString());
        Instant startAt = Instant.parse(request.path("startAt").asString());
        Instant deadline = startAt.atZone(java.time.ZoneId.of("Asia/Seoul"))
                .toLocalDate()
                .atStartOfDay(java.time.ZoneId.of("Asia/Seoul"))
                .toInstant();
        assertThat(Duration.between(saleOpenAt, deadline)).isGreaterThan(Duration.ofSeconds(20 + 1 + 8));
    }
}
