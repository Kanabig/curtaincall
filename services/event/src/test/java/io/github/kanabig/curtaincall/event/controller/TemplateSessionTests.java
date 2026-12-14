package io.github.kanabig.curtaincall.event.controller;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.service.LayoutTemplateService;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 좌석 템플릿 회차(POST /api/v1/admin/sessions)와 템플릿 조회(GET /api/v1/layouts/{key}). */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.kafka.listener.auto-startup=false", "curtaincall.outbox.relay.auto-start=false"})
@AutoConfigureTestRestTemplate
class TemplateSessionTests extends EventIntegrationTest {

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    LayoutTemplateService templates;

    @BeforeEach
    void createTemplates() {
        // 테이블을 비운 뒤라 기동 때 만든 템플릿을 다시 만든다
        templates.afterSingletonsInstantiated();
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, Object body, String key) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-User-Role", "ADMIN");
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private static Map<String, Object> body(String layoutKey, String grade) {
        OffsetDateTime now = OffsetDateTime.now();
        return Map.of(
                "layoutKey",
                layoutKey,
                "startAt",
                now.plusDays(2).toString(),
                "saleOpenAt",
                now.plusDays(1).toString(),
                "prices",
                List.of(Map.of("grade", grade, "price", 10000)),
                "admissionPerSecond",
                10,
                "maxActiveUsers",
                100);
    }

    private ResponseEntity<JsonNode> create(Object body, String key) {
        return call(HttpMethod.POST, "/api/v1/admin/sessions", body, key);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    @Test
    @DisplayName("템플릿 회차의 배치도는 좌석 수와 등급이 템플릿과 같고, 이벤트에 layoutKey·scale·rules가 있다")
    void createsFromTemplate() {
        ResponseEntity<JsonNode> created =
                create(body("SMALL@1", "1층석"), UUID.randomUUID().toString());

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode session = created.getBody();
        assertThat(session.has("performanceId")).isFalse();
        assertThat(session.has("venueId")).isFalse();
        assertThat(session.get("layoutKey").asString()).isEqualTo("SMALL@1");

        long id = session.get("sessionId").asLong();
        JsonNode seats = call(HttpMethod.GET, "/internal/sessions/" + id + "/seat-map", null, null)
                .getBody();
        assertThat(seats.size()).isEqualTo(70);
        assertThat(seats.get(0).get("grade").asString()).isEqualTo("1층석");
        assertThat(seats.get(0).get("price").asInt()).isEqualTo(10000);

        JsonNode payload = mapper.readTree(jdbc.queryForObject("SELECT payload FROM outbox", String.class))
                .get("payload");
        assertThat(payload.get("layoutKey").asString()).isEqualTo("SMALL@1");
        assertThat(payload.get("scale").asString()).isEqualTo("SMALL");
        assertThat(payload.get("rules").isObject()).isTrue();
        assertThat(payload.get("rules").isEmpty()).isTrue();

        ResponseEntity<JsonNode> detail = call(HttpMethod.GET, "/api/v1/sessions/" + id, null, null);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody().has("performanceId")).isFalse();
    }

    @Test
    @DisplayName("같은 생성 키는 처음 회차를 돌려주고, 다른 템플릿이면 409, 키가 없으면 400이다")
    void idempotencyKeyIsRequired() {
        String key = UUID.randomUUID().toString();
        Map<String, Object> request = body("SMALL@1", "1층석");
        long id = create(request, key).getBody().get("sessionId").asLong();

        ResponseEntity<JsonNode> again = create(request, key);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody().get("sessionId").asLong()).isEqualTo(id);

        var other = new java.util.HashMap<>(request);
        other.put("layoutKey", "PERF10K@1");
        assertThat(create(other, key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(create(request, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count("session")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    @DisplayName("없는 템플릿·대소문자가 다른 키·공연장 배치는 404, 등급이 다르면 400이고 회차를 만들지 않는다")
    void rejectsUnknownLayoutAndGrades() {
        jdbc.update("INSERT INTO hall_layout (layout_key, seat_count, generated_at) VALUES ('H-01', 1, NOW(6))");
        jdbc.update("INSERT INTO hall_seat (seat_id, layout_key, floor, section, row_label, seat_no, x, y, depth,"
                + " wheelchair) VALUES (1, 'H-01', 1, 'A', 'A', 1, 1, 1, 0, FALSE)");
        for (String key : new String[] {"SMALL@9", "small@1", "H-01"}) {
            ResponseEntity<JsonNode> response =
                    create(body(key, "1층석"), UUID.randomUUID().toString());
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(response.getBody().get("code").asString()).isEqualTo("LAYOUT_NOT_FOUND");
        }
        ResponseEntity<JsonNode> grade =
                create(body("SMALL@1", "VIP"), UUID.randomUUID().toString());
        assertThat(grade.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(grade.getBody().get("code").asString()).isEqualTo("PRICE_GRADE_MISMATCH");
        assertThat(count("session")).isZero();
    }

    @Test
    @DisplayName("가격을 바꿀 때도 템플릿 등급을 기준으로 본다")
    void updateChecksTemplateGrades() {
        long id = create(body("SMALL@1", "1층석"), UUID.randomUUID().toString())
                .getBody()
                .get("sessionId")
                .asLong();
        String path = "/api/v1/admin/sessions/" + id;

        assertThat(patch(path, "VIP").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(patch(path, "1층석").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<JsonNode> patch(String path, String grade) {
        // TestRestTemplate의 기본 요청 팩토리가 PATCH를 보낸다
        return call(HttpMethod.PATCH, path, Map.of("prices", List.of(Map.of("grade", grade, "price", 20000))), null);
    }

    @Test
    @DisplayName("템플릿 조회는 좌석 수·등급·층/구역을 로그인 없이 돌려준다")
    void layout() {
        ResponseEntity<JsonNode> response = rest.getForEntity("/api/v1/layouts/SMALL@1", JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode layout = response.getBody();
        assertThat(layout.get("key").asString()).isEqualTo("SMALL@1");
        assertThat(layout.get("seatCount").asInt()).isEqualTo(70);
        assertThat(layout.get("grades").size()).isEqualTo(1);
        assertThat(layout.get("grades").get(0).get("name").asString()).isEqualTo("1층석");
        assertThat(layout.get("grades").get(0).get("upToDepth").asInt()).isEqualTo(1000);
        assertThat(layout.get("floors").get(0).get("floor").asInt()).isEqualTo(1);
        List<String> sections = new ArrayList<>();
        layout.get("floors").get(0).get("sections").forEach(s -> sections.add(s.asString()));
        assertThat(sections).containsExactly("A");

        assertThat(rest.getForEntity("/api/v1/layouts/SMALL@9", JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
