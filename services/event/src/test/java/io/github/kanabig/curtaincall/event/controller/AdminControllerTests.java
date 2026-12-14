package io.github.kanabig.curtaincall.event.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.testsupport.EventContract;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** ADM-1~4 관리자 API. 시각은 고정 시계로 다룬다. */
@AutoConfigureTestRestTemplate
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "curtaincall.kopis.scheduler.enabled=false",
            "curtaincall.kopis.bootstrap=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
@Import(AdminControllerTests.TestClockConfig.class)
class AdminControllerTests extends EventIntegrationTest {

    /** 가격 안내가 없는 공연의 기본 등급표와 같은 등급. */
    static final List<Map<String, Object>> DEFAULT_PRICES = List.of(
            Map.of("grade", "VIP", "price", 150000),
            Map.of("grade", "R", "price", 120000),
            Map.of("grade", "S", "price", 90000),
            Map.of("grade", "A", "price", 60000));

    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    static final Instant OPEN = NOW.plus(Duration.ofHours(2));
    static final Instant START = OPEN.plus(Duration.ofDays(7));

    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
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
    KafkaTemplate<String, String> kafka;

    long performanceId;

    @BeforeEach
    void seed() {
        clock.set(NOW);
        jdbc.update(
                "INSERT INTO hall (mt13id, mt10id, name, seat_scale, disabled_seat_scale) VALUES ('H-01', 'F1', 'h', 100, 2)");
        jdbc.update(
                "INSERT INTO performance (mt20id, name, mt10id, mt13id, start_date, end_date, detail_status, created_at, updated_at)"
                        + " VALUES ('PF1', '공연', 'F1', 'H-01', '2026-12-01', '2026-12-31', 'DONE', NOW(6), NOW(6))");
        jdbc.update(
                "INSERT INTO performance (mt20id, name, mt10id, mt13id, start_date, end_date, detail_status, created_at, updated_at)"
                        + " VALUES ('PF2', '대기', 'F1', NULL, '2026-12-01', '2026-12-31', 'PENDING', NOW(6), NOW(6))");
        performanceId = register("PF1").getBody().get("id").asLong();
    }

    ResponseEntity<JsonNode> call(String role, HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (role != null) {
            headers.set("X-User-Role", role);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    ResponseEntity<JsonNode> admin(HttpMethod method, String path, Object body) {
        return call("ADMIN", method, path, body);
    }

    ResponseEntity<JsonNode> register(String kopisId) {
        return admin(HttpMethod.POST, "/api/v1/admin/performances", Map.of("kopisId", kopisId));
    }

    Map<String, Object> sessionBody(Instant open) {
        return Map.of(
                "startAt",
                iso(START),
                "saleOpenAt",
                iso(open),
                "prices",
                DEFAULT_PRICES,
                "admissionPerSecond",
                50,
                "maxActiveUsers",
                500);
    }

    static String iso(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.ofHours(9)).toString();
    }

    long createSession(Instant open) {
        ResponseEntity<JsonNode> response =
                admin(HttpMethod.POST, "/api/v1/admin/performances/" + performanceId + "/sessions", sessionBody(open));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().get("sessionId").asLong();
    }

    List<String> outboxTypes() {
        return jdbc.queryForList("SELECT event_type FROM outbox ORDER BY id", String.class);
    }

    JsonNode lastOutboxPayload() throws Exception {
        String json = jdbc.queryForObject("SELECT payload FROM outbox ORDER BY id DESC LIMIT 1", String.class);
        return mapper.readTree(json).get("payload");
    }

    @Test
    @DisplayName("ADMIN이 아니면 관리자 API는 모두 403이다")
    void nonAdminForbidden() {
        for (String role : new String[] {null, "USER"}) {
            assertThat(call(role, HttpMethod.POST, "/api/v1/admin/performances", Map.of("kopisId", "PF1"))
                            .getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(call(role, HttpMethod.DELETE, "/api/v1/admin/sessions/1", null)
                            .getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            ResponseEntity<JsonNode> sync = call(role, HttpMethod.POST, "/api/v1/admin/kopis/sync", null);
            assertThat(sync.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(sync.getBody().get("code").asText()).isEqualTo("FORBIDDEN");
        }
    }

    @Test
    @DisplayName("회차 응답에는 입장 속도와 상한이 있다")
    void sessionResponsesHaveAdmissionFields() {
        long sessionId = createSession(OPEN);

        JsonNode session = call(null, HttpMethod.GET, "/api/v1/sessions/" + sessionId, null)
                .getBody();
        assertThat(session.get("admissionPerSecond").asInt()).isEqualTo(50);
        assertThat(session.get("maxActiveUsers").asInt()).isEqualTo(500);
        JsonNode item = call(null, HttpMethod.GET, "/api/v1/performances/" + performanceId, null)
                .getBody()
                .get("sessions")
                .get(0);
        assertThat(item.get("admissionPerSecond").asInt()).isEqualTo(50);
        assertThat(item.get("maxActiveUsers").asInt()).isEqualTo(500);
    }

    @Test
    @DisplayName("공연 등록은 처음 201, 다시 하면 같은 ID로 200이고 동기화되지 않은 공연은 409, 없는 공연은 404다")
    void registerPerformance() {
        ResponseEntity<JsonNode> again = register("PF1");
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody().get("id").asLong()).isEqualTo(performanceId);
        assertThat(register("PF2").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(register("PF2").getBody().get("code").asText()).isEqualTo("PERFORMANCE_NOT_SYNCED");
        assertThat(register("NOPE").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hall_seat WHERE mt13id = 'H-01'", Integer.class))
                .isEqualTo(100);
    }

    @Test
    @DisplayName("회차를 등록하면 SessionCreated가 전체 값으로 outbox에 쌓이고 시각은 오프셋을 포함한 ISO-8601이다")
    void createPublishesEvent() throws Exception {
        long id = createSession(OPEN);

        assertThat(outboxTypes()).containsExactly("SessionCreated");
        JsonNode payload = lastOutboxPayload();
        assertThat(payload.get("sessionId").asLong()).isEqualTo(id);
        assertThat(payload.get("performanceId").asLong()).isEqualTo(performanceId);
        assertThat(payload.get("venueId").asText()).isEqualTo("H-01");
        assertThat(OffsetDateTime.parse(payload.get("startAt").asText()).toInstant())
                .isEqualTo(START);
        assertThat(payload.get("startAt").asText()).endsWith("+09:00");
        assertThat(OffsetDateTime.parse(payload.get("saleOpenAt").asText()).toInstant())
                .isEqualTo(OPEN);
        assertThat(payload.get("prices")).hasSize(4);
        assertThat(payload.get("admissionPerSecond").asInt()).isEqualTo(50);
        assertThat(payload.get("maxActiveUsers").asInt()).isEqualTo(500);
        assertThat(payload.has("seats")).isFalse();
        assertThat(jdbc.queryForObject("SELECT message_key FROM outbox", String.class))
                .isEqualTo(String.valueOf(id));
    }

    @Test
    @DisplayName("회차 등록 값 검증: 오픈이 과거, 시작이 오픈보다 앞, 등급 중복, 가격 목록 없음은 400이고 이벤트가 없다")
    void createValidation() {
        String path = "/api/v1/admin/performances/" + performanceId + "/sessions";
        assertThat(admin(HttpMethod.POST, path, sessionBody(NOW.minusSeconds(1)))
                        .getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(admin(HttpMethod.POST, path, sessionBody(START.plusSeconds(1)))
                        .getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> dup = new java.util.HashMap<>(sessionBody(OPEN));
        dup.put("prices", List.of(Map.of("grade", "R", "price", 1000), Map.of("grade", "R", "price", 2000)));
        assertThat(admin(HttpMethod.POST, path, dup).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        dup.put("prices", List.of());
        assertThat(admin(HttpMethod.POST, path, dup).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(admin(HttpMethod.POST, "/api/v1/admin/performances/999/sessions", sessionBody(OPEN))
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(outboxTypes()).isEmpty();
    }

    @Test
    @DisplayName("가격 등급이 공연 등급표와 다르면(누락·초과) 등록과 수정이 400 PRICE_GRADE_MISMATCH이고 이벤트가 없다")
    void priceGradesMustMatchLayoutGrades() {
        String path = "/api/v1/admin/performances/" + performanceId + "/sessions";
        Map<String, Object> body = new java.util.HashMap<>(sessionBody(OPEN));

        body.put("prices", DEFAULT_PRICES.subList(0, 3));
        ResponseEntity<JsonNode> missing = admin(HttpMethod.POST, path, body);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().get("code").asText()).isEqualTo("PRICE_GRADE_MISMATCH");

        List<Map<String, Object>> extra = new java.util.ArrayList<>(DEFAULT_PRICES);
        extra.add(Map.of("grade", "B", "price", 30000));
        body.put("prices", extra);
        assertThat(admin(HttpMethod.POST, path, body).getBody().get("code").asText())
                .isEqualTo("PRICE_GRADE_MISMATCH");

        body.put("prices", List.of(Map.of("grade", "R", "price", 120000), Map.of("grade", "S", "price", 90000)));
        assertThat(admin(HttpMethod.POST, path, body).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(outboxTypes()).isEmpty();

        long id = createSession(OPEN);
        ResponseEntity<JsonNode> update =
                admin(HttpMethod.PATCH, "/api/v1/admin/sessions/" + id, Map.of("prices", DEFAULT_PRICES.subList(1, 4)));
        assertThat(update.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(update.getBody().get("code").asText()).isEqualTo("PRICE_GRADE_MISMATCH");
        assertThat(outboxTypes()).containsExactly("SessionCreated");
    }

    @Test
    @DisplayName("가격 안내를 읽은 공연은 그 등급표의 등급과 맞아야 한다")
    void priceGradesFollowParsedGuidance() {
        jdbc.update("UPDATE performance SET price_guidance = 'R석 99,000원, S석 77,000원' WHERE mt20id = 'PF1'");
        String path = "/api/v1/admin/performances/" + performanceId + "/sessions";
        Map<String, Object> body = new java.util.HashMap<>(sessionBody(OPEN));

        assertThat(admin(HttpMethod.POST, path, body).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        body.put("prices", List.of(Map.of("grade", "R석", "price", 99000), Map.of("grade", "S석", "price", 77000)));
        assertThat(admin(HttpMethod.POST, path, body).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    @DisplayName("오픈 10분 전보다 이른 시각에는 일정·가격도 수정되고 SessionUpdated가 바뀐 뒤 전체 값을 싣는다")
    void updateBeforeLock() throws Exception {
        long id = createSession(OPEN);
        clock.set(OPEN.minus(Duration.ofMinutes(10)).minusMillis(1));

        ResponseEntity<JsonNode> response = admin(
                HttpMethod.PATCH,
                "/api/v1/admin/sessions/" + id,
                Map.of("saleOpenAt", iso(OPEN.plus(Duration.ofHours(1))), "admissionPerSecond", 80));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(outboxTypes()).containsExactly("SessionCreated", "SessionUpdated");
        JsonNode payload = lastOutboxPayload();
        assertThat(payload.get("admissionPerSecond").asInt()).isEqualTo(80);
        assertThat(payload.get("maxActiveUsers").asInt()).isEqualTo(500);
        assertThat(payload.get("prices")).hasSize(4);
        assertThat(OffsetDateTime.parse(payload.get("saleOpenAt").asText()).toInstant())
                .isEqualTo(OPEN.plus(Duration.ofHours(1)));
    }

    @Test
    @DisplayName("오픈 10분 전 정각부터는 일정·가격 수정이 409이고 입장 속도·활성 상한만 바뀐다")
    void updateLockBoundary() throws Exception {
        long id = createSession(OPEN);
        String path = "/api/v1/admin/sessions/" + id;
        clock.set(OPEN.minus(Duration.ofMinutes(10)));

        ResponseEntity<JsonNode> locked =
                admin(HttpMethod.PATCH, path, Map.of("saleOpenAt", iso(OPEN.plusSeconds(3600))));
        assertThat(locked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(locked.getBody().get("code").asText()).isEqualTo("SESSION_EDIT_LOCKED");
        assertThat(admin(HttpMethod.PATCH, path, Map.of("prices", DEFAULT_PRICES))
                        .getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(outboxTypes()).containsExactly("SessionCreated");

        ResponseEntity<JsonNode> throttle =
                admin(HttpMethod.PATCH, path, Map.of("admissionPerSecond", 10, "maxActiveUsers", 100));
        assertThat(throttle.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(lastOutboxPayload().get("maxActiveUsers").asInt()).isEqualTo(100);

        // 오픈 뒤에도 같다
        clock.set(OPEN.plusSeconds(30));
        assertThat(admin(HttpMethod.PATCH, path, Map.of("admissionPerSecond", 5))
                        .getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(admin(HttpMethod.PATCH, path, Map.of("startAt", iso(START.plusSeconds(60))))
                        .getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("오픈 시각을 이미 잠긴 구간 안으로 옮기는 수정은 400이고, 빈 수정도 400이다")
    void updateCannotMoveIntoLockWindow() {
        long id = createSession(OPEN);
        String path = "/api/v1/admin/sessions/" + id;
        assertThat(admin(HttpMethod.PATCH, path, Map.of("saleOpenAt", iso(NOW.plus(Duration.ofMinutes(9)))))
                        .getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(admin(HttpMethod.PATCH, path, Map.of()).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(admin(HttpMethod.PATCH, "/api/v1/admin/sessions/999", Map.of("admissionPerSecond", 1))
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    ResponseEntity<JsonNode> close(long id) {
        return admin(HttpMethod.POST, "/api/v1/admin/sessions/" + id + "/close", null);
    }

    ResponseEntity<JsonNode> delete(long id) {
        return admin(HttpMethod.DELETE, "/api/v1/admin/sessions/" + id, null);
    }

    String lifecycle(long id) {
        return jdbc.queryForObject("SELECT lifecycle FROM session WHERE id = ?", String.class, id);
    }

    /** reservation이 보내는 메시지와 같은 골든에서 eventId, 회차, 닫기 버전만 바꾼다. */
    void sendSettled(String eventId, long sessionId, int closingVersion) throws Exception {
        // eventId를 마지막에 바꾼다. 먼저 바꾸면 UUID 안의 "101"까지 회차 번호로 바뀔 수 있다
        String message = EventContract.golden("SessionSettled")
                .replace("101", String.valueOf(sessionId))
                .replace("\"closingVersion\":1", "\"closingVersion\":" + closingVersion)
                .replace(EventContract.EVENT_ID, eventId);
        kafka.send("reservation.session", String.valueOf(sessionId), message).get();
    }

    void awaitConsumed(String eventId) {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT COUNT(*) FROM processed_event WHERE event_id = ?", Integer.class, eventId))
                        .isEqualTo(1));
    }

    @Test
    @DisplayName("닫기를 두 번 불러도 SessionClosing은 한 건이고, 닫은 회차는 수정할 수 없다")
    void closeIsIdempotent() throws Exception {
        long id = createSession(OPEN);
        clock.set(OPEN.plusSeconds(60));

        ResponseEntity<JsonNode> first = close(id);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(close(id).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(outboxTypes()).containsExactly("SessionCreated", "SessionClosing");
        assertThat(lifecycle(id)).isEqualTo("CLOSING");
        // compaction으로 이 레코드만 남아도 소비자가 상태를 만들 수 있게 전체 값을 싣는다
        JsonNode payload = lastOutboxPayload();
        assertThat(payload.get("closingVersion").asInt()).isEqualTo(1);
        assertThat(payload.get("status").asText()).isEqualTo("SUSPENDED");
        assertThat(payload.hasNonNull("saleOpenAt")).isTrue();
        assertThat(payload.get("prices")).hasSize(4);

        ResponseEntity<JsonNode> update =
                admin(HttpMethod.PATCH, "/api/v1/admin/sessions/" + id, Map.of("admissionPerSecond", 80));
        assertThat(update.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(update.getBody().get("code").asText()).isEqualTo("SESSION_NOT_ON_SALE");
        assertThat(close(999999).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("전환 기간의 suspend는 close와 같다")
    void suspendClosesSession() {
        long id = createSession(OPEN);
        String path = "/api/v1/admin/sessions/" + id + "/suspend";

        assertThat(admin(HttpMethod.POST, path, null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(admin(HttpMethod.POST, path, null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(outboxTypes()).containsExactly("SessionCreated", "SessionClosing");
    }

    @Test
    @DisplayName("버전이 다른 확인과 같은 확인의 재전달은 전이를 일으키지 않는다")
    void settleMovesToClosedOnce() throws Exception {
        long id = createSession(OPEN);
        String early = UUID.randomUUID().toString();
        sendSettled(early, id, 1);
        awaitConsumed(early);
        assertThat(lifecycle(id)).isEqualTo("ON_SALE");

        close(id);
        String stale = UUID.randomUUID().toString();
        sendSettled(stale, id, 2);
        awaitConsumed(stale);
        assertThat(lifecycle(id)).isEqualTo("CLOSING");

        String valid = UUID.randomUUID().toString();
        sendSettled(valid, id, 1);
        awaitConsumed(valid);
        assertThat(lifecycle(id)).isEqualTo("CLOSED");

        sendSettled(valid, id, 1);
        String again = UUID.randomUUID().toString();
        sendSettled(again, id, 1);
        awaitConsumed(again);
        assertThat(outboxTypes()).containsExactly("SessionCreated", "SessionClosing", "SessionClosed");
    }

    @Test
    @DisplayName("ON_SALE·CLOSING 삭제는 409, CLOSED 삭제는 SessionDeleted를 쌓고 이후 조회되지 않는다")
    void deleteOnlyWhenClosed() throws Exception {
        long id = createSession(OPEN);
        ResponseEntity<JsonNode> onSale = delete(id);
        assertThat(onSale.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(onSale.getBody().get("code").asText()).isEqualTo("SESSION_NOT_CLOSED");
        close(id);
        assertThat(delete(id).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        String ack = UUID.randomUUID().toString();
        sendSettled(ack, id, 1);
        awaitConsumed(ack);
        assertThat(delete(id).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(outboxTypes())
                .containsExactly("SessionCreated", "SessionClosing", "SessionClosed", "SessionDeleted");
        assertThat(call(null, HttpMethod.GET, "/api/v1/sessions/" + id, null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(null, HttpMethod.GET, "/api/v1/performances/" + performanceId, null)
                        .getBody()
                        .get("sessions"))
                .isEmpty();
        assertThat(delete(id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(close(id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    ResponseEntity<JsonNode> createWithKey(String key, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-User-Role", "ADMIN");
        headers.set("Idempotency-Key", key);
        return rest.exchange(
                "/api/v1/admin/performances/" + performanceId + "/sessions",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                JsonNode.class);
    }

    @Test
    @DisplayName("같은 키·같은 본문은 처음 회차를 돌려주고 SessionCreated는 한 건이다. 본문이 다르면 409다")
    void createWithIdempotencyKey() {
        String key = UUID.randomUUID().toString();
        ResponseEntity<JsonNode> first = createWithKey(key, sessionBody(OPEN));
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = first.getBody().get("sessionId").asLong();

        // 오픈 시각이 지난 뒤의 재요청도 값 검증에 걸리지 않는다
        clock.set(OPEN.plusSeconds(1));
        ResponseEntity<JsonNode> again = createWithKey(key, sessionBody(OPEN));
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody().get("sessionId").asLong()).isEqualTo(id);

        ResponseEntity<JsonNode> other = createWithKey(key, sessionBody(OPEN.plusSeconds(60)));
        assertThat(other.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(other.getBody().get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(outboxTypes()).containsExactly("SessionCreated");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session", Integer.class))
                .isEqualTo(1);

        ResponseEntity<JsonNode> found = admin(HttpMethod.GET, "/api/v1/admin/sessions?clientKey=" + key, null);
        assertThat(found.getBody().get("sessionId").asLong()).isEqualTo(id);
        assertThat(admin(HttpMethod.GET, "/api/v1/admin/sessions?clientKey=" + UUID.randomUUID(), null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(createWithKey("not-a-uuid", sessionBody(OPEN)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("같은 키 요청이 동시에 와도 회차는 하나다")
    void concurrentCreateWithSameKey() throws Exception {
        String key = UUID.randomUUID().toString();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Long>> calls = Collections.nCopies(8, () -> {
                ResponseEntity<JsonNode> response = createWithKey(key, sessionBody(OPEN));
                assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.OK);
                return response.getBody().get("sessionId").asLong();
            });
            Set<Long> ids = new HashSet<>();
            for (Future<Long> result : pool.invokeAll(calls)) {
                ids.add(result.get());
            }
            assertThat(ids).hasSize(1);
        }
        assertThat(outboxTypes()).containsExactly("SessionCreated");
    }

    @Test
    @DisplayName("KOPIS 수동 동기화는 202와 실행 ID를 돌려준다(fixture 모드)")
    void manualSync() {
        ResponseEntity<JsonNode> response = admin(HttpMethod.POST, "/api/v1/admin/kopis/sync", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long runId = response.getBody().get("runId").asLong();
        assertThat(jdbc.queryForObject("SELECT trigger_type FROM kopis_sync_run WHERE id = ?", String.class, runId))
                .isEqualTo("MANUAL");
    }

    @Autowired
    io.github.kanabig.curtaincall.event.repository.KopisSyncLockRepository syncLock;

    @Test
    @DisplayName("정기 동기화가 락을 쥔 동안 수동 요청은 409 KOPIS_SYNC_IN_PROGRESS이고 실행 이력이 늘지 않는다")
    void manualSyncWhileScheduledRunning() {
        Instant now = clock.instant();
        assertThat(syncLock.tryAcquire("kopis-sync", "scheduled", now, now.plusSeconds(60)))
                .isTrue();

        ResponseEntity<JsonNode> response = admin(HttpMethod.POST, "/api/v1/admin/kopis/sync", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().get("code").asText()).isEqualTo("KOPIS_SYNC_IN_PROGRESS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kopis_sync_run", Integer.class))
                .isZero();
    }
}
