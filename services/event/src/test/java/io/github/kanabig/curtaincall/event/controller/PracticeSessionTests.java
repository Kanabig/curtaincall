package io.github.kanabig.curtaincall.event.controller;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.service.PracticeSessionService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** PRA-1 연습 회차. 목록·검색·상세 제외, 사용자당 하나, 만료 삭제, 배치도 좌석 수. */
@AutoConfigureTestRestTemplate
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "curtaincall.kopis.scheduler.enabled=false",
            "curtaincall.kopis.bootstrap=false",
            "curtaincall.outbox.relay.auto-start=false",
            "curtaincall.practice.scheduler.enabled=false",
            "curtaincall.practice.max-seats=40"
        })
@Import(PracticeSessionTests.TestClockConfig.class)
class PracticeSessionTests extends EventIntegrationTest {

    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock practiceTestClock() {
            return new MutableClock(NOW);
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Seoul");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Autowired
    TestRestTemplate rest;

    @Autowired
    MutableClock clock;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    PracticeSessionService practice;

    long performanceId;

    @BeforeEach
    void seed() {
        clock.set(NOW);
        jdbc.update(
                "INSERT INTO hall (mt13id, mt10id, name, seat_scale, disabled_seat_scale) VALUES ('H-01', 'F1', 'h', 100, 2)");
        jdbc.update(
                "INSERT INTO performance (mt20id, name, mt10id, mt13id, start_date, end_date, detail_status, created_at, updated_at)"
                        + " VALUES ('PF1', '연습공연', 'F1', 'H-01', '2026-12-01', '2026-12-31', 'DONE', NOW(6), NOW(6))");
        jdbc.update(
                "INSERT INTO performance (mt20id, name, mt10id, mt13id, start_date, end_date, detail_status, created_at, updated_at)"
                        + " VALUES ('PF2', '미등록', 'F1', 'H-01', '2026-12-01', '2026-12-31', 'DONE', NOW(6), NOW(6))");
        performanceId = call("ADMIN", HttpMethod.POST, "/api/v1/admin/performances", Map.of("kopisId", "PF1"))
                .getBody()
                .get("id")
                .asLong();
    }

    ResponseEntity<JsonNode> call(String role, HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (role != null) {
            headers.set("X-User-Role", role);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    ResponseEntity<JsonNode> createPractice(long owner, int seatLimit, Instant open) {
        return createPractice(performanceId, owner, seatLimit, open);
    }

    ResponseEntity<JsonNode> createPractice(long perfId, long owner, int seatLimit, Instant open) {
        return call(
                "ADMIN",
                HttpMethod.POST,
                "/api/v1/admin/practice-sessions",
                Map.of(
                        "performanceId",
                        perfId,
                        "ownerUserId",
                        owner,
                        "seatLimit",
                        seatLimit,
                        "saleOpenAt",
                        OffsetDateTime.ofInstant(open, ZoneOffset.ofHours(9)).toString(),
                        "admissionPerSecond",
                        50,
                        "maxActiveUsers",
                        500));
    }

    long normalSession(Instant open) {
        Map<String, Object> body = Map.of(
                "startAt",
                OffsetDateTime.ofInstant(open.plus(Duration.ofDays(7)), ZoneOffset.ofHours(9))
                        .toString(),
                "saleOpenAt",
                OffsetDateTime.ofInstant(open, ZoneOffset.ofHours(9)).toString(),
                "prices",
                AdminControllerTests.DEFAULT_PRICES,
                "admissionPerSecond",
                50,
                "maxActiveUsers",
                500);
        return call("ADMIN", HttpMethod.POST, "/api/v1/admin/performances/" + performanceId + "/sessions", body)
                .getBody()
                .get("sessionId")
                .asLong();
    }

    int seatMapSize(long sessionId) {
        ResponseEntity<JsonNode> r = call(null, HttpMethod.GET, "/api/v1/sessions/" + sessionId + "/seat-map", null);
        return r.getStatusCode().is2xxSuccessful() ? r.getBody().size() : -1;
    }

    List<String> outboxTypes() {
        return jdbc.queryForList("SELECT event_type FROM outbox ORDER BY id", String.class);
    }

    @Test
    @DisplayName("연습 회차는 상한 안의 좌석으로 배치도가 열리고, 상한은 설정과 배치 좌석 수로 줄어든다")
    void seatMapUsesLimit() throws Exception {
        Instant open = NOW.plusSeconds(60);
        ResponseEntity<JsonNode> r = createPractice(1, 10, open);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = r.getBody().get("sessionId").asLong();
        assertThat(r.getBody().get("practice").get("ownerUserId").asLong()).isEqualTo(1);
        assertThat(OffsetDateTime.parse(
                                r.getBody().get("practice").get("expiresAt").asText())
                        .toInstant())
                .isEqualTo(NOW.plus(Duration.ofHours(1)));
        assertThat(r.getBody().get("replacedSessionId").isNull()).isTrue();
        assertThat(r.getBody().get("prices")).hasSize(4);
        assertThat(seatMapSize(id)).isEqualTo(10);

        // max-seats=40이 요청 값(500)을 줄인다. 배치(100석)가 더 크다
        long capped = createPractice(2, 500, open).getBody().get("sessionId").asLong();
        assertThat(seatMapSize(capped)).isEqualTo(40);
        assertThat(call(null, HttpMethod.GET, "/api/v1/sessions/" + capped, null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 이벤트는 일반 회차와 같은 형태이고 연습 필드가 없다
        assertThat(outboxTypes()).containsExactly("SessionCreated", "SessionCreated");
        JsonNode payload = mapper.readTree(
                        jdbc.queryForObject("SELECT payload FROM outbox ORDER BY id LIMIT 1", String.class))
                .get("payload");
        assertThat(payload.has("practice")).isFalse();
        assertThat(payload.has("seatLimit")).isFalse();
        assertThat(payload.get("venueId").asText()).isEqualTo("H-01");
    }

    @Test
    @DisplayName("연습 회차는 공개 목록, 필터, 검색, 공연 상세의 회차 목록에 나오지 않는다")
    void excludedFromPublicViews() {
        Instant open = NOW.plusSeconds(60);
        long practiceId = createPractice(1, 10, open).getBody().get("sessionId").asLong();
        clock.set(NOW.plusSeconds(120)); // 연습 회차는 열렸고 만료 전이다

        JsonNode detail = call(null, HttpMethod.GET, "/api/v1/performances/" + performanceId, null)
                .getBody();
        assertThat(detail.get("sessions")).isEmpty();

        for (String query :
                List.of("", "?saleState=ON_SALE", "?saleState=SCHEDULED", "?maxPrice=999999999", "?keyword=연습")) {
            JsonNode item = firstItem(call(null, HttpMethod.GET, "/api/v1/performances" + query, null)
                    .getBody());
            if (item != null) {
                // 공연은 등록돼 있으므로 목록에 있을 수 있지만 연습 회차 때문에 판매 중으로 보이면 안 된다
                assertThat(item.get("saleState").isNull()).as(query).isTrue();
                assertThat(item.get("nextSaleOpenAt").isNull()).as(query).isTrue();
                assertThat(item.get("minPrice") == null || item.get("minPrice").isNull())
                        .as(query)
                        .isTrue();
            }
        }
        assertThat(call(null, HttpMethod.GET, "/api/v1/performances?saleState=ON_SALE", null)
                        .getBody()
                        .get("totalElements")
                        .asLong())
                .isZero();
        assertThat(call(null, HttpMethod.GET, "/api/v1/performances?maxPrice=999999999", null)
                        .getBody()
                        .get("totalElements")
                        .asLong())
                .isZero();

        // 일반 회차가 같이 있으면 그것만 나온다
        long normal = normalSession(NOW.plus(Duration.ofHours(3)));
        detail = call(null, HttpMethod.GET, "/api/v1/performances/" + performanceId, null)
                .getBody();
        assertThat(detail.get("sessions")).hasSize(1);
        assertThat(detail.get("sessions").get(0).get("id").asLong()).isEqualTo(normal);
        assertThat(detail.get("sessions").get(0).get("id").asLong()).isNotEqualTo(practiceId);
        JsonNode item = firstItem(
                call(null, HttpMethod.GET, "/api/v1/performances", null).getBody());
        assertThat(item.get("saleState").asText()).isEqualTo("SCHEDULED");
    }

    JsonNode firstItem(JsonNode page) {
        JsonNode content = page.get("content");
        return content.isEmpty() ? null : content.get(0);
    }

    @Test
    @DisplayName("같은 사용자가 새로 만들면 이전 회차가 지워지고 SessionDeleted가 나가며 다른 사용자의 것은 그대로다")
    void oneSessionPerOwner() {
        Instant open = NOW.plusSeconds(60);
        long first = createPractice(1, 10, open).getBody().get("sessionId").asLong();
        long other = createPractice(2, 10, open).getBody().get("sessionId").asLong();

        ResponseEntity<JsonNode> again = createPractice(1, 20, open);
        assertThat(again.getBody().get("replacedSessionId").asLong()).isEqualTo(first);
        long second = again.getBody().get("sessionId").asLong();

        assertThat(seatMapSize(first)).isEqualTo(-1);
        assertThat(seatMapSize(second)).isEqualTo(20);
        assertThat(seatMapSize(other)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session", Integer.class))
                .isEqualTo(2);
        assertThat(outboxTypes())
                .containsExactly("SessionCreated", "SessionCreated", "SessionDeleted", "SessionCreated");
    }

    @Test
    @DisplayName("만료된 연습 회차만 지워지고 SessionDeleted가 나가며 배치도도 더는 열리지 않는다. 일반 회차는 건드리지 않는다")
    void purgeExpired() {
        long normal = normalSession(NOW.plus(Duration.ofHours(3)));
        long expiring = createPractice(1, 10, NOW.plusSeconds(60))
                .getBody()
                .get("sessionId")
                .asLong();
        clock.set(NOW.plus(Duration.ofMinutes(30)));
        long fresh = createPractice(2, 10, NOW.plus(Duration.ofMinutes(31)))
                .getBody()
                .get("sessionId")
                .asLong();
        assertThat(seatMapSize(expiring)).isEqualTo(10); // 캐시에 올려 둔다

        assertThat(practice.purgeExpired()).isZero();
        clock.set(NOW.plus(Duration.ofHours(1))); // 첫 회차의 만료 시각(경계 포함)

        assertThat(practice.purgeExpired()).isEqualTo(1);
        assertThat(seatMapSize(expiring)).isEqualTo(-1);
        assertThat(seatMapSize(fresh)).isEqualTo(10);
        assertThat(seatMapSize(normal)).isEqualTo(100);
        assertThat(outboxTypes()).endsWith("SessionDeleted");
        assertThat(jdbc.queryForObject(
                        "SELECT message_key FROM outbox WHERE event_type = 'SessionDeleted'", String.class))
                .isEqualTo(String.valueOf(expiring));
        assertThat(practice.purgeExpired()).isZero();
    }

    @Test
    @DisplayName("판매 등록되지 않았거나 없는 공연은 PERFORMANCE_NOT_REGISTERED 409이고 회차도 이벤트도 남지 않는다")
    void notRegistered() {
        long unregistered = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) + 100 FROM sale_performance", Long.class);
        ResponseEntity<JsonNode> r = createPractice(unregistered, 1, 10, NOW.plusSeconds(60));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(r.getBody().get("code").asText()).isEqualTo("PERFORMANCE_NOT_REGISTERED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session", Integer.class))
                .isZero();
        assertThat(outboxTypes()).isEmpty();
    }

    @Test
    @DisplayName("오픈 시각이 과거면 400이고 이전 연습 회차는 그대로다")
    void invalidOpenKeepsPrevious() {
        long first = createPractice(1, 10, NOW.plusSeconds(60))
                .getBody()
                .get("sessionId")
                .asLong();
        assertThat(createPractice(1, 10, NOW).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(seatMapSize(first)).isEqualTo(10);
    }

    @Test
    @DisplayName("연습 회차 삭제는 오픈 뒤에도 되고, 일반 회차는 404이며 ADMIN만 호출한다")
    void deleteOnlyPractice() {
        long normal = normalSession(NOW.plus(Duration.ofHours(3)));
        long id = createPractice(1, 10, NOW.plusSeconds(60))
                .getBody()
                .get("sessionId")
                .asLong();
        clock.set(NOW.plusSeconds(120));

        assertThat(call("USER", HttpMethod.DELETE, "/api/v1/admin/practice-sessions/" + id, null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call("ADMIN", HttpMethod.DELETE, "/api/v1/admin/practice-sessions/" + normal, null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call("ADMIN", HttpMethod.DELETE, "/api/v1/admin/practice-sessions/" + id, null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(seatMapSize(id)).isEqualTo(-1);
        assertThat(seatMapSize(normal)).isEqualTo(100);
        assertThat(outboxTypes()).endsWith("SessionDeleted");
    }

    @Test
    @DisplayName("같은 소유자의 동시 생성은 201 또는 409 PRACTICE_CONFLICT이고 500이 없으며 연습 회차는 하나만 남는다")
    void concurrentCreateSameOwner() throws Exception {
        for (int round = 0; round < 3; round++) {
            // 첫 라운드는 이전 회차 없음, 이후는 있음(교착은 이전 회차를 서로 지우려 할 때 난다)
            int threads = 8;
            var pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
            var start = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<ResponseEntity<JsonNode>>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return createPractice(7, 10, NOW.plusSeconds(60));
                }));
            }
            start.countDown();
            int created = 0;
            for (var f : futures) {
                ResponseEntity<JsonNode> r = f.get(30, java.util.concurrent.TimeUnit.SECONDS);
                if (r.getStatusCode() == HttpStatus.CREATED) {
                    created++;
                } else {
                    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(r.getBody().get("code").asText()).isEqualTo("PRACTICE_CONFLICT");
                }
            }
            pool.shutdown();
            assertThat(created).isGreaterThanOrEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session WHERE practice_owner_id = 7", Integer.class))
                    .isEqualTo(1);
        }
    }
}
