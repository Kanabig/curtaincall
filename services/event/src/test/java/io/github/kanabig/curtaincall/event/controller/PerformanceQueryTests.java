package io.github.kanabig.curtaincall.event.controller;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.client.KopisCallException;
import io.github.kanabig.curtaincall.event.client.KopisClient;
import io.github.kanabig.curtaincall.event.service.KopisSyncService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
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
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

/** EVT-5 공연·회차 조회. */
@AutoConfigureTestRestTemplate
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "curtaincall.kopis.scheduler.enabled=false",
            "curtaincall.kopis.bootstrap=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
@Import(PerformanceQueryTests.FixedClockConfig.class)
class PerformanceQueryTests extends EventIntegrationTest {

    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneId.of("Asia/Seoul"));
        }
    }

    @Autowired
    TestRestTemplate rest;

    @MockitoBean
    KopisClient kopisClient;

    @MockitoBean
    KopisSyncService sync;

    @BeforeEach
    void reset() {
        Mockito.reset(kopisClient, sync);
    }

    /** 공연을 KOPIS 동기화 결과로 넣고 판매 등록한다. 판매 등록 ID를 돌려준다. */
    long sale(String id, String name, String genre, String area, String state, String start, String end) {
        jdbc.update(
                "INSERT INTO performance (mt20id, name, mt10id, mt13id, facility_name, genre, area, state, start_date,"
                        + " end_date, detail_status, created_at, updated_at)"
                        + " VALUES (?, ?, 'F1', 'H-01', '시설', ?, ?, ?, ?, ?, 'DONE', NOW(6), NOW(6))",
                id,
                name,
                genre,
                area,
                state,
                start,
                end);
        jdbc.update("INSERT INTO sale_performance (mt20id, created_at) VALUES (?, NOW(6))", id);
        return jdbc.queryForObject("SELECT id FROM sale_performance WHERE mt20id = ?", Long.class, id);
    }

    /** 서울 시각 문자열을 JVM 시간대와 무관하게 같은 시각(Instant)으로 바꾼다. */
    static java.sql.Timestamp kst(String local) {
        return java.sql.Timestamp.from(java.time.LocalDateTime.parse(local.replace(' ', 'T'))
                .atZone(ZoneId.of("Asia/Seoul"))
                .toInstant());
    }

    long session(long performanceId, String startAt, String openAt, boolean suspended, Map<String, Integer> prices) {
        jdbc.update(
                "INSERT INTO session (performance_id, start_at, sale_open_at, admission_per_second, max_active_users,"
                        + " lifecycle, created_at, updated_at) VALUES (?, ?, ?, 100, 1000, ?, NOW(6), NOW(6))",
                performanceId,
                kst(startAt),
                kst(openAt),
                suspended ? "CLOSED" : "ON_SALE");
        long id = jdbc.queryForObject("SELECT MAX(id) FROM session", Long.class);
        prices.forEach((g, p) ->
                jdbc.update("INSERT INTO session_price (session_id, grade, price) VALUES (?, ?, ?)", id, g, p));
        return id;
    }

    JsonNode get(String path, Object... vars) {
        ResponseEntity<JsonNode> r = rest.getForEntity(path, JsonNode.class, vars);
        assertThat(r.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
        return r.getBody();
    }

    @Test
    @DisplayName("상세: KOPIS 정보와 시작 전 회차, 등급별 가격. 중지 회차는 SUSPENDED로 남고 지난 회차는 빠진다")
    void detail() {
        long id = sale("A", "오페라의 유령", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        jdbc.update(
                "UPDATE performance SET relates = '[{\"name\":\"예매처\",\"url\":\"http://x\"}]', runtime = '2시간' WHERE mt20id = 'A'");
        long later =
                session(id, "2026-12-25 19:00:00", "2026-12-10 10:00:00", false, Map.of("VIP", 150000, "S", 80000));
        long open = session(id, "2026-12-20 19:00:00", "2026-11-30 10:00:00", false, Map.of("S", 70000));
        long stopped = session(id, "2026-12-22 19:00:00", "2026-11-30 10:00:00", true, Map.of("S", 70000));
        session(id, "2026-11-25 19:00:00", "2026-11-01 10:00:00", false, Map.of("S", 70000));

        JsonNode d = get("/api/v1/performances/" + id);
        assertThat(d.get("kopisId").asText()).isEqualTo("A");
        assertThat(d.get("state").asText()).isEqualTo("ONGOING");
        assertThat(d.get("name").asText()).isEqualTo("오페라의 유령");
        assertThat(d.get("runtime").asText()).isEqualTo("2시간");
        assertThat(d.get("relates").get(0).get("name").asText()).isEqualTo("예매처");
        JsonNode sessions = d.get("sessions");
        assertThat(sessions).hasSize(3);
        assertThat(sessions.get(0).get("id").asLong()).isEqualTo(open);
        assertThat(sessions.get(0).get("saleState").asText()).isEqualTo("ON_SALE");
        assertThat(sessions.get(1).get("id").asLong()).isEqualTo(stopped);
        assertThat(sessions.get(1).get("saleState").asText()).isEqualTo("SUSPENDED");
        assertThat(sessions.get(2).get("id").asLong()).isEqualTo(later);
        assertThat(sessions.get(2).get("saleState").asText()).isEqualTo("SCHEDULED");
        assertThat(sessions.get(2).get("prices").get(0).get("grade").asText()).isEqualTo("VIP");
        assertThat(sessions.get(2).get("prices").get(0).get("price").asInt()).isEqualTo(150000);
        assertThat(sessions.get(2).get("startAt").asText()).isEqualTo("2026-12-25T19:00:00+09:00");

        assertThat(rest.getForEntity("/api/v1/performances/9999", JsonNode.class)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("상세 grades: 읽은 priceGuidance의 등급(비싼 순), 읽지 못하면 빈 목록")
    void expectedGrades() {
        long parsed = sale("G1", "등급 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        jdbc.update("UPDATE performance SET price_guidance = 'R석 99,000원, S석 77,000원' WHERE mt20id = 'G1'");
        long unparsed = sale("G2", "안내 불명 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        jdbc.update("UPDATE performance SET price_guidance = '현장판매 14,900원, 사전예약 9,900원' WHERE mt20id = 'G2'");

        JsonNode grades = get("/api/v1/performances/" + parsed).get("grades");
        assertThat(grades).hasSize(2);
        assertThat(grades.get(0).asText()).isEqualTo("R석");
        assertThat(grades.get(1).asText()).isEqualTo("S석");
        assertThat(get("/api/v1/performances/" + unparsed).get("grades")).isEmpty();
    }

    @Test
    @DisplayName("회차 조회: 시각에 따라 SCHEDULED, ON_SALE, SUSPENDED, CLOSED")
    void sessionState() {
        long p = sale("A", "공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        // 현재 2026-12-01T09:00+09:00(KST)
        long scheduled = session(p, "2026-12-20 19:00:00", "2026-12-05 10:00:00", false, Map.of("S", 1000));
        long onSale = session(p, "2026-12-20 19:00:00", "2026-11-30 10:00:00", false, Map.of("S", 1000));
        long suspended = session(p, "2026-12-20 19:00:00", "2026-11-30 10:00:00", true, Map.of("S", 1000));
        long closed = session(p, "2026-11-30 19:00:00", "2026-11-01 10:00:00", false, Map.of("S", 1000));

        assertThat(get("/api/v1/sessions/" + scheduled).get("saleState").asText())
                .isEqualTo("SCHEDULED");
        assertThat(get("/api/v1/sessions/" + onSale).get("saleState").asText()).isEqualTo("ON_SALE");
        assertThat(get("/api/v1/sessions/" + suspended).get("saleState").asText())
                .isEqualTo("SUSPENDED");
        JsonNode c = get("/api/v1/sessions/" + closed);
        assertThat(c.get("saleState").asText()).isEqualTo("CLOSED");
        assertThat(c.get("performanceId").asLong()).isEqualTo(p);
        assertThat(c.get("saleOpenAt").asText()).isEqualTo("2026-11-01T10:00:00+09:00");
        assertThat(rest.getForEntity("/api/v1/sessions/9999", JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("조회는 인증 헤더 없이 되고 KOPIS 호출을 하지 않는다")
    void publicAndNoKopisCalls() {
        long id = sale("A", "공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        get("/api/v1/performances/" + id);
        Mockito.verifyNoInteractions(kopisClient);
    }

    @Test
    @DisplayName("KOPIS가 실패하거나 동기화가 도는 중에도 조회는 마지막 동기화 결과를 돌려준다")
    void kopisFailureOrSyncInProgress() throws Exception {
        long id = sale("A", "공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        Mockito.when(kopisClient.listPerformances(
                        Mockito.any(), Mockito.any(), Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenThrow(new KopisCallException("5xx"));

        // 동기화가 끝나지 않은 채로 조회
        CountDownLatch release = new CountDownLatch(1);
        Mockito.doAnswer(inv -> {
                    inv.<java.util.function.LongConsumer>getArgument(1).accept(7L);
                    release.await(10, TimeUnit.SECONDS);
                    return null;
                })
                .when(sync)
                .sync(Mockito.eq("MANUAL"), Mockito.any());
        HttpHeaders admin = new HttpHeaders();
        admin.set("X-User-Role", "ADMIN");
        ResponseEntity<String> started =
                rest.exchange("/api/v1/admin/kopis/sync", HttpMethod.POST, new HttpEntity<>(admin), String.class);
        assertThat(started.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        assertThat(get("/api/v1/performances/" + id).get("name").asText()).isEqualTo("공연");
        release.countDown();
    }
}
