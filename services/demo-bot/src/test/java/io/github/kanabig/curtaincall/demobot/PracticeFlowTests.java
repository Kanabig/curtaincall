package io.github.kanabig.curtaincall.demobot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.demobot.dto.PracticeStatusResponse;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStatusResponse.Status;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** [PRA-2] 가짜 gateway를 상대로 연습 한 번을 끝까지 돌린다. 봇이 공개 경로만 쓰는지, 충돌과 초과 판매 검사가 맞는지 본다. */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Timeout(value = 3, unit = java.util.concurrent.TimeUnit.MINUTES)
class PracticeFlowTests {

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
        registry.add("demo-bot.gateway-url", GATEWAY::url);
        registry.add("demo-bot.admin-email", () -> FakeGateway.ADMIN_EMAIL);
        registry.add("demo-bot.admin-password", () -> FakeGateway.ADMIN_PASSWORD);
        registry.add("demo-bot.max-bots", () -> "20");
        registry.add("demo-bot.max-countdown-seconds", () -> "5");
    }

    @AfterAll
    static void stop() {
        GATEWAY.close();
    }

    @Autowired
    TestRestTemplate rest;

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, long userId, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Role", "ADMIN");
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    @Test
    @DisplayName("상한을 넘는 요청은 상한으로 줄어 실행되고, 봇이 점유 충돌을 겪으며 초과 판매 없이 끝난다")
    void runsPracticeToTheEnd() {
        ResponseEntity<JsonNode> config = call(HttpMethod.GET, "/api/v1/practice/config", 1, null);
        assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(config.getBody().path("maxBots").asInt()).isEqualTo(20);

        ResponseEntity<JsonNode> started = call(
                HttpMethod.POST,
                "/api/v1/practice",
                7,
                Map.of("performanceId", 5, "bots", 500, "countdownSeconds", 600, "reaction", "FAST"));
        assertThat(started.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode applied = started.getBody().path("applied");
        assertThat(applied.path("bots").asInt()).isEqualTo(20);
        assertThat(applied.path("countdownSeconds").asInt()).isEqualTo(5);
        JsonNode created = GATEWAY.createRequests.getLast();
        assertThat(created.path("prices").size()).isEqualTo(2);
        assertThat(created.path("prices").get(0).path("grade").asString()).isEqualTo("VIP");
        String practiceId = started.getBody().path("practiceId").asString();

        // 진행 중인 연습이 있으면 다른 연습은 시작하지 못한다(봇 총량 제한)
        assertThat(call(HttpMethod.POST, "/api/v1/practice", 1, Map.of("performanceId", 5))
                        .getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> {
                    PracticeStatusResponse status = status(7, practiceId);
                    assertThat(status.status()).isEqualTo(Status.FINISHED);
                });

        PracticeStatusResponse result = status(7, practiceId);
        assertThat(result.bots().planned()).isEqualTo(20);
        assertThat(result.bots().entered()).isEqualTo(20);
        assertThat(result.bots().finished()).isEqualTo(20);
        assertThat(result.holds().attempts()).isGreaterThan(result.holds().succeeded());
        assertThat(result.holds().conflicts()).isPositive();
        assertThat(result.orders().confirmed()).isPositive();
        assertThat(result.seatsTotal()).isEqualTo(30);
        assertThat(result.seatsTakenByBots()).isEqualTo(GATEWAY.soldCount());
        assertThat(result.duplicateSeats()).isZero();
        // 전부 팔렸다면 봇이 모두 먼저 끝나도 매진으로 판정한다
        assertThat(result.soldOut()).isEqualTo(GATEWAY.soldCount() == result.seatsTotal());
        assertThat(GATEWAY.doubleSold.get()).isZero();

        // 봇 계정은 풀로 쓴다: 가입은 봇 수만큼(+모니터용 1), 같은 계정으로 다시 가입하지 않는다
        assertThat(GATEWAY.signUps.get()).isLessThanOrEqualTo(21);
        // gateway 공개 경로만 썼다
        assertThat(GATEWAY.paths).allMatch(path -> path.contains(" /api/v1/"));
        assertThat(GATEWAY.paths).noneMatch(path -> path.contains("/internal"));

        // 회차는 연습이 끝날 때 중지한다. 공연 미등록은 event의 사유를 그대로 전한다
        assertThat(GATEWAY.suspends.get()).isEqualTo(1);
        ResponseEntity<JsonNode> rejected = call(HttpMethod.POST, "/api/v1/practice", 7, Map.of("performanceId", 409));
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejected.getBody().path("code").asString()).isEqualTo("PERFORMANCE_NOT_REGISTERED");
        assertThat(call(HttpMethod.POST, "/api/v1/practice", 7, Map.of("performanceId", 404))
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(call(HttpMethod.DELETE, "/api/v1/practice/" + practiceId, 7, null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        // 이미 중지한 회차는 다시 중지하지 않는다
        assertThat(GATEWAY.suspends.get()).isEqualTo(1);
        assertThat(call(HttpMethod.GET, "/api/v1/practice/" + practiceId, 7, null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private PracticeStatusResponse status(long userId, String practiceId) {
        return rest.exchange(
                        "/api/v1/practice/" + practiceId,
                        HttpMethod.GET,
                        new HttpEntity<>(null, headers(userId)),
                        PracticeStatusResponse.class)
                .getBody();
    }

    private static HttpHeaders headers(long userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Role", "ADMIN");
        return headers;
    }
}
