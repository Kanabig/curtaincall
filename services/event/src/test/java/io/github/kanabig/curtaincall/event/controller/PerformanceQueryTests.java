package io.github.kanabig.curtaincall.event.controller;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.client.KopisCallException;
import io.github.kanabig.curtaincall.event.client.KopisClient;
import io.github.kanabig.curtaincall.event.dto.Category;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.Filter;
import io.github.kanabig.curtaincall.event.dto.PerformanceSort;
import io.github.kanabig.curtaincall.event.dto.PerformanceState;
import io.github.kanabig.curtaincall.event.dto.SaleStateFilter;
import io.github.kanabig.curtaincall.event.repository.PerformanceQueryRepository;
import io.github.kanabig.curtaincall.event.repository.PerformanceQueryRepository.Built;
import io.github.kanabig.curtaincall.event.service.KopisSyncService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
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

/** EVT-4, EVT-5 공연·회차 조회. */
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

    @Autowired
    PerformanceQueryRepository repository;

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
                        + " suspended, created_at, updated_at) VALUES (?, ?, ?, 100, 1000, ?, NOW(6), NOW(6))",
                performanceId,
                kst(startAt),
                kst(openAt),
                suspended);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM session", Long.class);
        prices.forEach((g, p) ->
                jdbc.update("INSERT INTO session_price (session_id, grade, price) VALUES (?, ?, ?)", id, g, p));
        return id;
    }

    static Filter filter(
            String region,
            String genre,
            LocalDate from,
            LocalDate to,
            PerformanceState state,
            Integer maxPrice,
            String keyword) {
        return new Filter(
                region == null ? null : List.of(region),
                genre == null ? null : List.of(genre),
                from,
                to,
                state,
                null,
                null,
                maxPrice,
                keyword,
                null);
    }

    JsonNode get(String path, Object... vars) {
        ResponseEntity<JsonNode> r = rest.getForEntity(path, JsonNode.class, vars);
        assertThat(r.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
        return r.getBody();
    }

    List<String> names(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("content").forEach(n -> out.add(n.get("name").asText()));
        return out;
    }

    @Test
    @DisplayName("지역·장르·기간·공연 상태·키워드 필터와 조합")
    void filters() {
        sale("A", "오페라의 유령", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        sale("B", "레미제라블", "뮤지컬", "부산", "공연예정", "2027-02-01", "2027-03-31");
        sale("C", "백조의 호수", "무용", "서울", "공연예정", "2027-01-10", "2027-01-20");
        // 등록되지 않은 공연은 목록에 없다
        jdbc.update(
                "INSERT INTO performance (mt20id, name, genre, area, state, start_date, end_date, created_at, updated_at)"
                        + " VALUES ('X', '미등록', '뮤지컬', '서울', '공연중', '2026-11-01', '2027-01-31', NOW(6), NOW(6))");

        assertThat(names(get("/api/v1/performances"))).containsExactly("오페라의 유령", "백조의 호수", "레미제라블");
        assertThat(get("/api/v1/performances").get("totalElements").asLong()).isEqualTo(3);
        assertThat(names(get("/api/v1/performances?region=서울"))).containsExactly("오페라의 유령", "백조의 호수");
        assertThat(names(get("/api/v1/performances?genre=뮤지컬"))).containsExactly("오페라의 유령", "레미제라블");
        assertThat(names(get("/api/v1/performances?state=UPCOMING"))).containsExactly("백조의 호수", "레미제라블");
        // 기간은 겹치는 공연: 2027-01-15~2027-01-16 에는 A(~1/31)와 C(1/10~1/20)
        assertThat(names(get("/api/v1/performances?from=2027-01-15&to=2027-01-16")))
                .containsExactly("오페라의 유령", "백조의 호수");
        assertThat(names(get("/api/v1/performances?from=2027-03-01"))).containsExactly("레미제라블");
        assertThat(names(get("/api/v1/performances?keyword=호수"))).containsExactly("백조의 호수");
        assertThat(names(get("/api/v1/performances?region=서울&genre=뮤지컬&state=ONGOING&keyword=유령")))
                .containsExactly("오페라의 유령");
        assertThat(names(get("/api/v1/performances?region=부산&genre=무용"))).isEmpty();

        // 응답의 state는 영문 코드
        JsonNode first = get("/api/v1/performances").get("content");
        assertThat(first.get(0).get("state").asText()).isEqualTo("ONGOING");
        assertThat(first.get(2).get("state").asText()).isEqualTo("UPCOMING");
    }

    @Test
    @DisplayName("장르는 여러 값이면 OR, 한 값이면 그 장르만")
    void multipleGenres() {
        sale("A", "a", "무용(서양/한국무용)", "서울", "공연중", "2026-11-01", "2027-01-31");
        sale("B", "b", "대중무용", "서울", "공연중", "2026-11-02", "2027-01-31");
        sale("C", "c", "뮤지컬", "서울", "공연중", "2026-11-03", "2027-01-31");

        assertThat(names(get("/api/v1/performances?genre={g}", "대중무용"))).containsExactly("b");
        assertThat(names(get("/api/v1/performances?genre={a}&genre={b}", "무용(서양/한국무용)", "대중무용")))
                .containsExactly("a", "b");
        assertThat(names(get("/api/v1/performances?genre={g}", "대중무용,뮤지컬"))).containsExactly("b", "c");
        assertThat(names(get("/api/v1/performances?genre="))).hasSize(3);
    }

    @Test
    @DisplayName("목록의 saleState·nextSaleOpenAt은 판매할 수 있는 회차 기준이다")
    void listSaleFields() {
        // 현재 2026-12-01T09:00+09:00(KST)
        long open = sale("A", "a", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        long soon = sale("B", "b", "뮤지컬", "서울", "공연중", "2026-11-02", "2027-01-31");
        long none = sale("C", "c", "뮤지컬", "서울", "공연중", "2026-11-03", "2027-01-31");
        session(open, "2026-12-20 19:00:00", "2026-11-30 10:00:00", false, Map.of("S", 1000));
        session(open, "2026-12-21 19:00:00", "2026-12-07 10:00:00", false, Map.of("S", 1000));
        session(soon, "2026-12-20 19:00:00", "2026-12-09 10:00:00", false, Map.of("S", 2000));
        session(soon, "2026-12-21 19:00:00", "2026-12-05 14:00:00", false, Map.of("VIP", 9000, "S", 3000));
        session(soon, "2026-12-22 19:00:00", "2026-12-02 10:00:00", true, Map.of("S", 500));
        session(none, "2026-11-20 19:00:00", "2026-11-01 10:00:00", false, Map.of("S", 1000));

        JsonNode content = get("/api/v1/performances").get("content");
        assertThat(content.get(0).get("saleState").asText()).isEqualTo("ON_SALE");
        assertThat(content.get(0).get("nextSaleOpenAt").asText()).isEqualTo("2026-12-07T10:00:00+09:00");
        assertThat(content.get(1).get("saleState").asText()).isEqualTo("SCHEDULED");
        assertThat(content.get(1).get("nextSaleOpenAt").asText()).isEqualTo("2026-12-05T14:00:00+09:00");
        assertThat(content.get(1).get("minPrice").asInt()).isEqualTo(2000);
        assertThat(content.get(2).get("saleState").isNull()).isTrue();
        assertThat(content.get(2).get("nextSaleOpenAt").isNull()).isTrue();
        assertThat(content.get(2).get("minPrice").isNull()).isTrue();
    }

    @Test
    @DisplayName("지역·판매 상태·하위 분류는 같은 항목 OR, 항목 간 AND")
    void multiValueFilters() {
        // 현재 2026-12-01T09:00+09:00(KST)
        long open = sale("A", "판매 중", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        long soon = sale("B", "판매 예정", "뮤지컬", "부산", "공연예정", "2026-12-02", "2027-03-31");
        long both = sale("C", "판매 중이고 예정도 있음", "뮤지컬", "대구", "공연예정", "2026-12-03", "2027-01-20");
        long stopped = sale("D", "중지·지난 회차만", "뮤지컬", "서울", "공연중", "2026-12-04", "2027-01-20");
        session(open, "2026-12-20 19:00:00", "2026-11-30 10:00:00", false, Map.of("S", 1000));
        session(soon, "2026-12-20 19:00:00", "2026-12-05 10:00:00", false, Map.of("S", 1000));
        session(both, "2026-12-20 19:00:00", "2026-11-30 10:00:00", false, Map.of("S", 1000));
        session(both, "2026-12-21 19:00:00", "2026-12-05 10:00:00", false, Map.of("S", 1000));
        session(stopped, "2026-12-20 19:00:00", "2026-11-30 10:00:00", true, Map.of("S", 1000));
        session(stopped, "2026-11-20 19:00:00", "2026-11-01 10:00:00", false, Map.of("S", 1000));
        jdbc.update("UPDATE performance SET is_child = TRUE WHERE mt20id IN ('A', 'B')");
        jdbc.update("UPDATE performance SET is_visit = TRUE, is_child = FALSE WHERE mt20id = 'C'");
        jdbc.update("UPDATE performance SET is_daehakro = TRUE WHERE mt20id = 'D'");

        assertThat(names(get("/api/v1/performances?region=서울&region=부산")))
                .containsExactly("판매 중", "판매 예정", "중지·지난 회차만");
        assertThat(names(get("/api/v1/performances?saleState=ON_SALE"))).containsExactly("판매 중", "판매 중이고 예정도 있음");
        assertThat(names(get("/api/v1/performances?saleState=SCHEDULED"))).containsExactly("판매 예정");
        assertThat(names(get("/api/v1/performances?saleState=ON_SALE,SCHEDULED")))
                .containsExactly("판매 중", "판매 예정", "판매 중이고 예정도 있음");
        assertThat(names(get("/api/v1/performances?category=VISIT&category=DAEHAKRO")))
                .containsExactly("판매 중이고 예정도 있음", "중지·지난 회차만");
        assertThat(names(get("/api/v1/performances?region=서울,대구&saleState=ON_SALE&category=CHILD,VISIT")))
                .containsExactly("판매 중", "판매 중이고 예정도 있음");
        assertThat(names(get("/api/v1/performances?region=부산,대구&saleState=ON_SALE&category=CHILD")))
                .isEmpty();
        assertThat(get("/api/v1/performances?saleState=ON_SALE&size=1")
                        .get("totalElements")
                        .asLong())
                .isEqualTo(2);
        // 빈 값은 조건이 없는 것과 같다
        assertThat(names(get("/api/v1/performances?region=&saleState=&category=&sort=")))
                .hasSize(4);
    }

    @Test
    @DisplayName("정렬: 임박순(기본)·종료 임박순·최신 등록순, 같은 값은 판매 등록 순서")
    void sorting() {
        sale("A", "a", "뮤지컬", "서울", "공연중", "2026-12-03", "2027-01-31");
        sale("B", "b", "뮤지컬", "서울", "공연중", "2026-12-01", "2027-03-31");
        sale("C", "c", "뮤지컬", "서울", "공연중", "2026-12-02", "2027-01-31");

        assertThat(names(get("/api/v1/performances"))).containsExactly("b", "c", "a");
        assertThat(names(get("/api/v1/performances?sort=START"))).containsExactly("b", "c", "a");
        assertThat(names(get("/api/v1/performances?sort=END"))).containsExactly("a", "c", "b");
        assertThat(names(get("/api/v1/performances?sort=RECENT"))).containsExactly("c", "b", "a");
    }

    @Test
    @DisplayName("키워드의 % _ \\ 는 문자 그대로 비교한다")
    void keywordWildcardsAreLiteral() {
        sale("A", "100% 라이브", "콘서트", "서울", "공연중", "2026-11-01", "2027-01-31");
        sale("B", "1000 라이브", "콘서트", "서울", "공연중", "2026-11-01", "2027-01-31");
        sale("C", "a_b", "콘서트", "서울", "공연중", "2026-11-01", "2027-01-31");
        sale("D", "axb", "콘서트", "서울", "공연중", "2026-11-01", "2027-01-31");

        assertThat(names(get("/api/v1/performances?keyword={k}", "100%"))).containsExactly("100% 라이브");
        assertThat(names(get("/api/v1/performances?keyword={k}", "a_b"))).containsExactly("a_b");
    }

    @Test
    @DisplayName("maxPrice는 판매할 수 있는 회차의 최저 등급가 기준이고 중지·종료 회차는 보지 않는다")
    void maxPrice() {
        long cheap = sale("A", "싼 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        long pricey = sale("B", "비싼 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        long suspended = sale("C", "중지된 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        long past = sale("D", "지난 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        sale("E", "회차 없는 공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
        session(cheap, "2026-12-20 19:00:00", "2026-12-01 10:00:00", false, Map.of("VIP", 150000, "S", 50000));
        session(pricey, "2026-12-20 19:00:00", "2026-12-01 10:00:00", false, Map.of("VIP", 200000, "S", 90000));
        session(suspended, "2026-12-20 19:00:00", "2026-12-01 10:00:00", true, Map.of("S", 10000));
        session(past, "2026-11-20 19:00:00", "2026-11-01 10:00:00", false, Map.of("S", 10000));

        assertThat(names(get("/api/v1/performances?maxPrice=60000"))).containsExactly("싼 공연");
        assertThat(names(get("/api/v1/performances?maxPrice=100000"))).containsExactly("싼 공연", "비싼 공연");
        assertThat(names(get("/api/v1/performances?maxPrice=1000"))).isEmpty();

        JsonNode page = get("/api/v1/performances");
        assertThat(page.get("content").get(0).get("minPrice").asInt()).isEqualTo(50000);
        assertThat(page.get("content").get(1).get("minPrice").asInt()).isEqualTo(90000);
        assertThat(page.get("content").get(2).get("minPrice").isNull()).isTrue();
    }

    @Test
    @DisplayName("페이지네이션과 범위 검사")
    void paging() {
        for (int i = 0; i < 5; i++) {
            sale("P" + i, "공연" + i, "뮤지컬", "서울", "공연중", "2026-11-0" + (i + 1), "2027-01-31");
        }
        JsonNode second = get("/api/v1/performances?page=1&size=2");
        assertThat(names(second)).containsExactly("공연2", "공연3");
        assertThat(second.get("page").asInt()).isEqualTo(1);
        assertThat(second.get("size").asInt()).isEqualTo(2);
        assertThat(second.get("totalElements").asLong()).isEqualTo(5);
        assertThat(get("/api/v1/performances?size=100").get("content")).hasSize(5);

        for (String bad : List.of(
                "size=101",
                "size=0",
                "page=-1",
                "from=2027-02-01&to=2027-01-01",
                "maxPrice=-1",
                "state=공연중",
                "state=ON_SALE",
                "state=ongoing",
                "saleState=SUSPENDED",
                "category=FESTIVAL",
                "category=child",
                "sort=POPULAR")) {
            ResponseEntity<JsonNode> r = rest.getForEntity("/api/v1/performances?" + bad, JsonNode.class);
            assertThat(r.getStatusCode()).as(bad).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(r.getBody().get("code").asText()).isEqualTo("INVALID_REQUEST");
        }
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
        get("/api/v1/performances?keyword=공연");
        get("/api/v1/performances/" + id);
        Mockito.verifyNoInteractions(kopisClient);
    }

    @Test
    @DisplayName("KOPIS가 실패하거나 동기화가 도는 중에도 조회는 마지막 동기화 결과를 돌려준다")
    void kopisFailureOrSyncInProgress() throws Exception {
        sale("A", "공연", "뮤지컬", "서울", "공연중", "2026-11-01", "2027-01-31");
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

        assertThat(names(get("/api/v1/performances"))).containsExactly("공연");
        release.countDown();
    }

    @Test
    @DisplayName("목록·건수 쿼리의 EXPLAIN에 type=ALL이 없다")
    void explainHasNoFullScan() {
        // 옵티마이저는 작은 테이블이면 풀스캔을 고르므로 운영 규모에 가깝게 채운다: KOPIS 공연 6,000건 중 300건 판매 등록, 회차 900개
        String[] genres = {"뮤지컬", "연극", "무용", "콘서트", "클래식"};
        String[] areas = {"서울", "부산", "대구", "경기", "제주"};
        String[] states = {"공연예정", "공연중", "공연완료"};
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            LocalDate start = LocalDate.of(2026, 1, 1).plusDays(i % 500);
            rows.add(new Object[] {
                "E" + i, "공연 " + i, genres[i % 5], areas[(i / 5) % 5], states[i % 3], start, start.plusDays(30)
            });
        }
        jdbc.batchUpdate(
                "INSERT INTO performance (mt20id, name, genre, area, state, start_date, end_date, detail_status,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 'DONE', NOW(6), NOW(6))",
                rows);
        for (int i = 0; i < 6000; i += 20) {
            jdbc.update("INSERT INTO sale_performance (mt20id, created_at) VALUES (?, NOW(6))", "E" + i);
        }
        jdbc.update(
                "INSERT INTO session (performance_id, start_at, sale_open_at, admission_per_second, max_active_users,"
                        + " created_at, updated_at) SELECT id, '2027-01-01 19:00:00', '2026-12-01 10:00:00', 100, 1000,"
                        + " NOW(6), NOW(6) FROM sale_performance");
        jdbc.update("INSERT INTO session_price (session_id, grade, price) SELECT id, 'S', 50000 FROM session");
        for (String t : List.of("performance", "sale_performance", "session", "session_price")) {
            jdbc.execute("ANALYZE TABLE " + t);
        }

        List<Filter> filters = List.of(
                filter(null, null, null, null, null, null, null),
                filter("서울", null, null, null, null, null, null),
                filter(null, "뮤지컬", null, null, null, null, null),
                filter(null, null, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 1), null, null, null),
                filter(null, null, null, null, PerformanceState.ONGOING, null, null),
                filter(null, null, null, null, null, 60000, null),
                new Filter(
                        List.of("서울", "부산"),
                        null,
                        null,
                        null,
                        null,
                        List.of(SaleStateFilter.ON_SALE, SaleStateFilter.SCHEDULED),
                        List.of(Category.CHILD),
                        null,
                        null,
                        PerformanceSort.RECENT),
                filter(null, null, null, null, null, null, "공연 1"),
                filter("서울", "뮤지컬", LocalDate.of(2026, 3, 1), null, PerformanceState.ONGOING, 60000, "공연"));
        for (Filter f : filters) {
            for (Built q : List.of(repository.listQuery(f, 0, 20, NOW), repository.countQuery(f, NOW))) {
                List<Map<String, Object>> plan =
                        jdbc.queryForList("EXPLAIN " + q.sql(), q.args().toArray());
                assertThat(plan)
                        .as("%s %s", f, q.sql())
                        .allSatisfy(r -> assertThat(r.get("type")).isNotEqualTo("ALL"));
            }
        }
    }
}
