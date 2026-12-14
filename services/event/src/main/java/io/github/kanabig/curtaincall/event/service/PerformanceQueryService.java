package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PerformanceDetail;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PriceItem;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.SessionDetail;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.SessionItem;
import io.github.kanabig.curtaincall.event.dto.PerformanceState;
import io.github.kanabig.curtaincall.event.dto.SaleState;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.error.EventErrorCode;
import io.github.kanabig.curtaincall.event.repository.PerformanceQueryRepository;
import io.github.kanabig.curtaincall.event.repository.SessionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** [EVT-5] 공연·회차 조회. 읽기 전용이고 KOPIS 상태와 무관하게 DB의 마지막 동기화 결과를 돌려준다. */
@Service
public class PerformanceQueryService {

    private final PerformanceQueryRepository performances;
    private final SessionRepository sessions;
    private final KopisProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PriceGuidanceParser priceParser;

    public PerformanceQueryService(
            PerformanceQueryRepository performances,
            SessionRepository sessions,
            KopisProperties properties,
            Clock clock,
            ObjectMapper mapper,
            PriceGuidanceParser priceParser) {
        this.performances = performances;
        this.sessions = sessions;
        this.properties = properties;
        this.clock = clock;
        this.mapper = mapper;
        this.priceParser = priceParser;
    }

    public PerformanceDetail get(long id) {
        var row = performances.find(id).orElseThrow(() -> new BusinessException(EventErrorCode.PERFORMANCE_NOT_FOUND));
        Instant now = clock.instant();
        List<SessionItem> items = sessions.findUpcoming(id, now).stream()
                .map(s -> new SessionItem(
                        s.id(),
                        format(s.startAt()),
                        format(s.saleOpenAt()),
                        SaleState.of(s.suspended(), s.saleOpenAt(), s.startAt(), now),
                        prices(s),
                        s.admissionPerSecond(),
                        s.maxActiveUsers()))
                .toList();
        return new PerformanceDetail(
                row.id(),
                row.kopisId(),
                row.name(),
                row.genre(),
                row.area(),
                PerformanceState.fromKopis(row.state()),
                row.startDate(),
                row.endDate(),
                row.openRun(),
                row.venueId(),
                row.facilityName(),
                row.poster(),
                row.runtime(),
                row.age(),
                row.priceGuidance(),
                row.dateGuidance(),
                parse(row.relates()),
                expectedGrades(row.priceGuidance()),
                items,
                row.cast(),
                row.producer(),
                strings(row.introImages()),
                row.categories(),
                row.venue());
    }

    /** 회차 등록 때 가격을 받아야 하는 등급(SessionAdminService.checkGrades의 기대 등급). 읽지 못한 안내문이면 빈 목록이다. */
    private List<String> expectedGrades(String priceGuidance) {
        var table = priceParser.parse(priceGuidance);
        return table.parsed() ? table.tiers().stream().map(t -> t.grade()).toList() : List.of();
    }

    public SessionDetail getSession(long id) {
        SaleSession s = sessions.find(id).orElseThrow(() -> new BusinessException(EventErrorCode.SESSION_NOT_FOUND));
        return new SessionDetail(
                s.id(),
                s.performanceId(),
                format(s.startAt()),
                format(s.saleOpenAt()),
                SaleState.of(s.suspended(), s.saleOpenAt(), s.startAt(), clock.instant()),
                prices(s),
                s.admissionPerSecond(),
                s.maxActiveUsers());
    }

    private static List<PriceItem> prices(SaleSession s) {
        return s.prices().stream().map(p -> new PriceItem(p.grade(), p.price())).toList();
    }

    private String format(Instant instant) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.ofInstant(instant, properties.zone()));
    }

    private List<String> strings(String json) {
        JsonNode node = parse(json);
        return node == null
                ? List.of()
                : node.valueStream().map(JsonNode::asString).toList();
    }

    private JsonNode parse(String json) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (JacksonException e) {
            return null;
        }
    }
}
