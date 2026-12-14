package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.error.CommonErrorCode;
import io.github.kanabig.curtaincall.event.config.EventTopicsConfig;
import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.dto.SessionPayload;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.CreateRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.PriceRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.TemplateCreateRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.UpdateRequest;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.entity.SaleSession.Lifecycle;
import io.github.kanabig.curtaincall.event.entity.SaleSession.Price;
import io.github.kanabig.curtaincall.event.error.EventErrorCode;
import io.github.kanabig.curtaincall.event.repository.SalePerformanceRepository;
import io.github.kanabig.curtaincall.event.repository.SessionRepository;
import io.github.kanabig.curtaincall.outbox.relay.OutboxWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * ADM-2, ADM-3. 회차 등록·수정·닫기·삭제. 변경과 이벤트(Outbox)는 같은 트랜잭션이다. 닫으면(CLOSING) reservation이 진행 중인 일을 끝낸 뒤 SessionSettled로 알리고, 그때 CLOSED가 된다. 삭제는 CLOSED에서만
 * 하고, 재고·주문 정리는 SessionDeleted를 받은 reservation이 한다.
 */
@Service
public class SessionAdminService {

    /** 오픈 이 시간 전부터는 입장 속도·활성 상한만 바꾼다. 오픈 시각 변경이 이벤트 지연으로 queue에 늦게 닿는 경우를 막는다. */
    public static final Duration EDIT_LOCK_BEFORE_OPEN = Duration.ofMinutes(10);

    private static final String CREATED = "SessionCreated";
    private static final String UPDATED = "SessionUpdated";
    private static final String CLOSING = "SessionClosing";
    private static final String CLOSED = "SessionClosed";
    private static final String DELETED = "SessionDeleted";

    /** 두 생성 요청이 함께 쓰는 값. */
    private record Schedule(
            Instant startAt,
            Instant saleOpenAt,
            List<PriceRequest> prices,
            int admissionPerSecond,
            int maxActiveUsers) {}

    private final SessionRepository sessions;
    private final SalePerformanceRepository performances;
    private final OutboxWriter outbox;
    private final KopisProperties properties;
    private final PriceGuidanceParser priceParser;
    private final SeatMapService seatMaps;
    private final LayoutQueryService layouts;
    private final Clock clock;
    private final TransactionTemplate tx;

    public SessionAdminService(
            SessionRepository sessions,
            SalePerformanceRepository performances,
            OutboxWriter outbox,
            KopisProperties properties,
            PriceGuidanceParser priceParser,
            SeatMapService seatMaps,
            LayoutQueryService layouts,
            Clock clock,
            TransactionTemplate tx) {
        this.sessions = sessions;
        this.performances = performances;
        this.outbox = outbox;
        this.properties = properties;
        this.priceParser = priceParser;
        this.seatMaps = seatMaps;
        this.layouts = layouts;
        this.clock = clock;
        this.tx = tx;
    }

    /** created가 false면 같은 생성 키로 이미 만든 회차다. */
    public record Creation(SaleSession session, boolean created) {}

    /** 공연 회차. 생성 키는 선택이다. */
    public Creation create(long performanceId, CreateRequest request, String clientKey) {
        Schedule schedule = new Schedule(
                request.startAt().toInstant(),
                request.saleOpenAt().toInstant(),
                request.prices(),
                request.admissionPerSecond(),
                request.maxActiveUsers());
        return createOnce(clientKey, String.valueOf(performanceId), schedule, (key, hash) -> {
            if (performances.findHallId(performanceId).isEmpty()) {
                throw new BusinessException(EventErrorCode.PERFORMANCE_NOT_FOUND);
            }
            return insert(performanceId, null, schedule, prices -> checkGrades(performanceId, prices), key, hash);
        });
    }

    /** 좌석 템플릿 회차. 생성 키가 있어야 한다. */
    public Creation create(TemplateCreateRequest request, String clientKey) {
        if (clientKey == null) {
            throw invalid("Idempotency-Key 헤더가 필요하다");
        }
        Schedule schedule = new Schedule(
                request.startAt().toInstant(),
                request.saleOpenAt().toInstant(),
                request.prices(),
                request.admissionPerSecond(),
                request.maxActiveUsers());
        String layoutKey = request.layoutKey();
        return createOnce(
                clientKey,
                "layout:" + layoutKey,
                schedule,
                (key, hash) ->
                        insert(null, layoutKey, schedule, prices -> checkTemplateGrades(layoutKey, prices), key, hash));
    }

    /**
     * clientKey가 있으면 키당 회차를 하나만 만든다. 응답을 잃고 다시 보낸 요청은 오픈 시각이 지났을 수 있어 값 검증보다 키를 먼저 본다. 동시에 온 같은 키는 UNIQUE 제약에서 한쪽이 실패하고, 롤백한 뒤 다시
     * 읽는다.
     *
     * @param source 무엇으로 만드는지. 같은 키의 요청을 비교할 때 본문과 함께 본다
     */
    private Creation createOnce(
            String clientKey, String source, Schedule schedule, BiFunction<String, String, SaleSession> insert) {
        if (clientKey == null) {
            return new Creation(tx.execute(status -> insert.apply(null, null)), true);
        }
        String key = normalizeKey(clientKey);
        String hash = requestHash(source, schedule);
        Optional<Creation> existing = replay(key, hash);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return new Creation(tx.execute(status -> insert.apply(key, hash)), true);
        } catch (DuplicateKeyException e) {
            return replay(key, hash).orElseThrow(() -> e);
        }
    }

    /** 생성 키로 만든 회차. 삭제했으면 없는 것으로 본다. */
    @Transactional(readOnly = true)
    public SaleSession findByClientKey(String clientKey) {
        return sessions.findByClientKey(normalizeKey(clientKey))
                .flatMap(k -> sessions.find(k.sessionId()))
                .orElseThrow(() -> new BusinessException(EventErrorCode.SESSION_NOT_FOUND));
    }

    private Optional<Creation> replay(String clientKey, String requestHash) {
        return sessions.findByClientKey(clientKey).map(k -> {
            if (!k.requestHash().equals(requestHash)) {
                throw new BusinessException(EventErrorCode.IDEMPOTENCY_KEY_REUSED);
            }
            return new Creation(sessions.findIncludingDeleted(k.sessionId()).orElseThrow(), false);
        });
    }

    private SaleSession insert(
            Long performanceId,
            String layoutKey,
            Schedule schedule,
            Consumer<List<Price>> gradeCheck,
            String clientKey,
            String requestHash) {
        Instant now = clock.instant();
        if (!schedule.saleOpenAt().isAfter(now)) {
            throw invalid("판매 오픈 시각은 현재보다 뒤여야 한다");
        }
        if (!schedule.startAt().isAfter(schedule.saleOpenAt())) {
            throw invalid("공연 시작은 판매 오픈보다 뒤여야 한다");
        }
        List<Price> prices = toPrices(schedule.prices());
        gradeCheck.accept(prices);
        long id = sessions.insert(
                performanceId,
                layoutKey,
                schedule.startAt(),
                schedule.saleOpenAt(),
                prices,
                schedule.admissionPerSecond(),
                schedule.maxActiveUsers(),
                clientKey,
                requestHash,
                now);
        SaleSession created = sessions.find(id).orElseThrow();
        outbox.append(EventTopicsConfig.SESSION_TOPIC, String.valueOf(id), CREATED, payload(created));
        return created;
    }

    @Transactional
    public SaleSession update(long id, UpdateRequest request) {
        SaleSession current = lock(id);
        if (current.closed()) {
            throw new BusinessException(EventErrorCode.SESSION_NOT_ON_SALE);
        }
        Instant now = clock.instant();
        boolean scheduleChange = request.startAt() != null || request.saleOpenAt() != null || request.prices() != null;
        if (!scheduleChange && request.admissionPerSecond() == null && request.maxActiveUsers() == null) {
            throw invalid("바꿀 값이 없다");
        }
        if (scheduleChange && locked(current, now)) {
            throw new BusinessException(EventErrorCode.SESSION_EDIT_LOCKED);
        }
        Instant startAt = request.startAt() == null
                ? current.startAt()
                : request.startAt().toInstant();
        Instant saleOpenAt = request.saleOpenAt() == null
                ? current.saleOpenAt()
                : request.saleOpenAt().toInstant();
        if (request.saleOpenAt() != null && saleOpenAt.isBefore(now.plus(EDIT_LOCK_BEFORE_OPEN))) {
            // 이미 잠금 구간 안으로 옮기면 제한을 피할 수 있다
            throw invalid("판매 오픈 시각은 지금부터 10분 뒤 이후여야 한다");
        }
        if (!startAt.isAfter(saleOpenAt)) {
            throw invalid("공연 시작은 판매 오픈보다 뒤여야 한다");
        }
        List<Price> prices = request.prices() == null ? null : toPrices(request.prices());
        if (prices != null) {
            if (current.layoutKey() != null) {
                checkTemplateGrades(current.layoutKey(), prices);
            } else {
                checkGrades(current.performanceId(), prices);
            }
        }
        SaleSession next = new SaleSession(
                id,
                current.performanceId(),
                current.venueId(),
                current.layoutKey(),
                startAt,
                saleOpenAt,
                prices == null ? current.prices() : prices,
                request.admissionPerSecond() == null ? current.admissionPerSecond() : request.admissionPerSecond(),
                request.maxActiveUsers() == null ? current.maxActiveUsers() : request.maxActiveUsers(),
                current.lifecycle(),
                current.closingVersion());
        sessions.update(next, prices, now);
        seatMaps.evictAfterCommit(id);
        SaleSession saved = sessions.find(id).orElseThrow();
        outbox.append(EventTopicsConfig.SESSION_TOPIC, String.valueOf(id), UPDATED, payload(saved));
        return saved;
    }

    @Transactional
    public void delete(long id) {
        if (lock(id).lifecycle() != Lifecycle.CLOSED) {
            throw new BusinessException(EventErrorCode.SESSION_NOT_CLOSED);
        }
        sessions.markDeleted(id, clock.instant());
        seatMaps.evictAfterCommit(id);
        outbox.append(EventTopicsConfig.SESSION_TOPIC, String.valueOf(id), DELETED, Map.of("sessionId", id));
    }

    /** 이미 닫은 회차는 다시 닫아도 이벤트를 또 내지 않는다. */
    @Transactional
    public SaleSession close(long id) {
        SaleSession current = lock(id);
        if (current.closed()) {
            return current;
        }
        sessions.close(id, clock.instant());
        return publishFull(id, CLOSING);
    }

    /** reservation의 닫기 완료 확인. CLOSING이 아니거나 닫기 버전이 다르면(중복·지난 확인·삭제한 회차) 아무것도 하지 않는다. */
    @Transactional
    public void settle(long id, long closingVersion) {
        if (sessions.markClosed(id, closingVersion, clock.instant())) {
            publishFull(id, CLOSED);
        }
    }

    /** event.session은 compaction 토픽이라 마지막 레코드만 남을 수 있다. 소비자가 이것만으로 상태를 만들 수 있게 전체 값을 싣는다. */
    private SaleSession publishFull(long id, String eventType) {
        SaleSession saved = sessions.find(id).orElseThrow();
        outbox.append(EventTopicsConfig.SESSION_TOPIC, String.valueOf(id), eventType, payload(saved));
        return saved;
    }

    /**
     * 가격표의 등급은 공연의 등급표(배치의 등급)와 같아야 한다. 배치의 모든 등급에 가격이 있어야 좌석 가격이 비지 않고, 배치에 없는 등급은 어느 좌석에도 붙지 않는다.
     */
    private void checkGrades(long performanceId, List<Price> prices) {
        String guidance = performances.findPriceGuidance(performanceId);
        Set<String> expected = new HashSet<>();
        priceParser.parse(guidance).tiers().forEach(t -> expected.add(t.grade()));
        requireSameGrades(expected, prices);
    }

    private void checkTemplateGrades(String layoutKey, List<Price> prices) {
        Set<String> expected = new HashSet<>();
        layouts.get(layoutKey).grades().forEach(g -> expected.add(g.name()));
        requireSameGrades(expected, prices);
    }

    private static void requireSameGrades(Set<String> expected, List<Price> prices) {
        Set<String> given = new HashSet<>();
        prices.forEach(p -> given.add(p.grade()));
        if (!expected.equals(given)) {
            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(given);
            Set<String> extra = new TreeSet<>(given);
            extra.removeAll(expected);
            throw new BusinessException(
                    EventErrorCode.PRICE_GRADE_MISMATCH, "가격이 없는 등급 " + missing + ", 배치에 없는 등급 " + extra);
        }
    }

    private SaleSession lock(long id) {
        return sessions.findForUpdate(id).orElseThrow(() -> new BusinessException(EventErrorCode.SESSION_NOT_FOUND));
    }

    /** 오픈 10분 전 시각 이후(경계 포함)면 잠긴다. */
    private static boolean locked(SaleSession session, Instant now) {
        return !now.isBefore(session.saleOpenAt().minus(EDIT_LOCK_BEFORE_OPEN));
    }

    private SessionPayload payload(SaleSession session) {
        return SessionPayload.of(session, properties.zone(), clock.instant());
    }

    private static List<Price> toPrices(List<PriceRequest> requests) {
        Set<String> grades = new HashSet<>();
        for (PriceRequest r : requests) {
            if (!grades.add(r.grade())) {
                throw invalid("등급이 중복되었다: " + r.grade());
            }
        }
        return requests.stream().map(r -> new Price(r.grade(), r.price())).toList();
    }

    private static String normalizeKey(String key) {
        try {
            String normalized = UUID.fromString(key).toString();
            if (normalized.equalsIgnoreCase(key)) {
                return normalized;
            }
        } catch (IllegalArgumentException e) {
            // 아래에서 같이 거절한다
        }
        throw invalid("Idempotency-Key는 UUID여야 한다");
    }

    /** 같은 요청인지 가리는 값. 표기만 다른 시각(오프셋)과 가격 순서는 같은 요청으로 본다. */
    private static String requestHash(String source, Schedule schedule) {
        StringBuilder body = new StringBuilder()
                .append(source)
                .append('\n')
                .append(schedule.startAt())
                .append('\n')
                .append(schedule.saleOpenAt())
                .append('\n')
                .append(schedule.admissionPerSecond())
                .append('\n')
                .append(schedule.maxActiveUsers());
        schedule.prices().stream()
                .map(p -> p.grade() + '=' + p.price())
                .sorted()
                .forEach(p -> body.append('\n').append(p));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(body.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static BusinessException invalid(String detail) {
        return new BusinessException(CommonErrorCode.INVALID_REQUEST, detail);
    }
}
