package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.error.CommonErrorCode;
import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.dto.Category;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.Filter;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PerformanceDetail;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PerformancePage;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PriceItem;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.SessionDetail;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.SessionItem;
import io.github.kanabig.curtaincall.event.dto.PerformanceState;
import io.github.kanabig.curtaincall.event.dto.SaleState;
import io.github.kanabig.curtaincall.event.dto.TicketInfo;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.error.EventErrorCode;
import io.github.kanabig.curtaincall.event.repository.PerformanceQueryRepository;
import io.github.kanabig.curtaincall.event.repository.SessionRepository;
import io.github.kanabig.curtaincall.event.repository.TicketInfoRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** [EVT-4, EVT-5] 공연·회차 조회. 읽기 전용이고 KOPIS 상태와 무관하게 DB의 마지막 동기화 결과를 돌려준다. */
@Service
public class PerformanceQueryService {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    private static final int MAX_KEYWORD = 100;

    private final PerformanceQueryRepository performances;
    private final SessionRepository sessions;
    private final KopisProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PriceGuidanceParser priceParser;

    private final TicketInfoRepository ticketInfos;

    public PerformanceQueryService(
            PerformanceQueryRepository performances,
            SessionRepository sessions,
            KopisProperties properties,
            Clock clock,
            ObjectMapper mapper,
            PriceGuidanceParser priceParser,
            TicketInfoRepository ticketInfos) {
        this.ticketInfos = ticketInfos;
        this.performances = performances;
        this.sessions = sessions;
        this.properties = properties;
        this.clock = clock;
        this.mapper = mapper;
        this.priceParser = priceParser;
    }

    /** [ADM-1] 관리자용 목록. 조건은 state·keyword만 받고 나머지는 걸지 않는다. */
    public PerformancePage listForAdmin(PerformanceState state, String keyword, int page, int size) {
        return list(new Filter(null, null, null, null, state, null, null, null, keyword, null), page, size);
    }

    public PerformancePage list(Filter filter, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "page는 0 이상, size는 1~%d".formatted(MAX_SIZE));
        }
        if (filter.from() != null && filter.to() != null && filter.from().isAfter(filter.to())) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "from이 to보다 늦다");
        }
        if (filter.maxPrice() != null && filter.maxPrice() < 0) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "maxPrice는 0 이상");
        }
        Filter f = normalize(filter);
        Instant now = clock.instant();
        return new PerformancePage(
                performances.list(f, page, size, now, properties.zone()), page, size, performances.count(f, now));
    }

    private static Filter normalize(Filter f) {
        String keyword = blankToNull(f.keyword());
        if (keyword != null && keyword.length() > MAX_KEYWORD) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "keyword는 %d자 이하".formatted(MAX_KEYWORD));
        }
        if (f.categories() != null && f.categories().contains(Category.FESTIVAL)) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "FESTIVAL은 조건으로 쓸 수 없다");
        }
        return new Filter(
                distinct(stripped(f.regions())),
                distinct(stripped(f.genres())),
                f.from(),
                f.to(),
                f.state(),
                distinct(f.saleStates()),
                distinct(f.categories()),
                f.maxPrice(),
                keyword,
                f.sort());
    }

    private static List<String> stripped(List<String> values) {
        return values == null
                ? null
                : values.stream().map(PerformanceQueryService::blankToNull).toList();
    }

    /** 빈 값을 빼고 중복을 없앤다. */
    private static <T> List<T> distinct(List<T> values) {
        return values == null
                ? List.of()
                : values.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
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

    /** [NTF-1] 예매 메일의 공연명·일시·좌석 표기. */
    public TicketInfo getTicketInfo(long sessionId, List<Long> seatIds) {
        var session = ticketInfos
                .findSession(sessionId)
                .orElseThrow(() -> new BusinessException(EventErrorCode.SESSION_NOT_FOUND));
        return new TicketInfo(
                session.performanceName(),
                format(session.startAt()),
                ticketInfos.findSeats(session.venueId(), seatIds));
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
