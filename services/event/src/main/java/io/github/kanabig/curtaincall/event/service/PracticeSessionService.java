package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.common.web.error.CommonErrorCode;
import io.github.kanabig.curtaincall.event.config.EventTopicsConfig;
import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.config.PracticeProperties;
import io.github.kanabig.curtaincall.event.dto.PracticeSessionView;
import io.github.kanabig.curtaincall.event.dto.PracticeSessionView.Practice;
import io.github.kanabig.curtaincall.event.dto.SessionPayload;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.PracticeRequest;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.entity.SaleSession.Price;
import io.github.kanabig.curtaincall.event.error.EventErrorCode;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository;
import io.github.kanabig.curtaincall.event.repository.SalePerformanceRepository;
import io.github.kanabig.curtaincall.event.repository.SessionRepository;
import io.github.kanabig.curtaincall.outbox.relay.OutboxWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRA-1. 연습 회차 생성·삭제·만료 정리. 연습 회차는 일반 회차와 같은 행·같은 이벤트(SessionCreated, SessionDeleted)를 쓰므로 reservation·queue에는
 * 분기가 없다. 달라지는 것은 공개 조회에서 빠지는 것(session.practice_owner_id)과 배치도의 좌석 수(session.seat_limit)뿐이다.
 */
@Service
public class PracticeSessionService {

    private static final Logger log = LoggerFactory.getLogger(PracticeSessionService.class);

    private final SessionRepository sessions;
    private final SalePerformanceRepository performances;
    private final HallSeatRepository seats;
    private final OutboxWriter outbox;
    private final PriceGuidanceParser priceParser;
    private final SeatMapService seatMaps;
    private final PracticeProperties properties;
    private final KopisProperties kopis;
    private final Clock clock;

    public PracticeSessionService(
            SessionRepository sessions,
            SalePerformanceRepository performances,
            HallSeatRepository seats,
            OutboxWriter outbox,
            PriceGuidanceParser priceParser,
            SeatMapService seatMaps,
            PracticeProperties properties,
            KopisProperties kopis,
            Clock clock) {
        this.sessions = sessions;
        this.performances = performances;
        this.seats = seats;
        this.outbox = outbox;
        this.priceParser = priceParser;
        this.seatMaps = seatMaps;
        this.properties = properties;
        this.kopis = kopis;
        this.clock = clock;
    }

    @Transactional
    public PracticeSessionView create(PracticeRequest request) {
        Instant now = clock.instant();
        Instant saleOpenAt = request.saleOpenAt().toInstant();
        if (!saleOpenAt.isAfter(now)) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "판매 오픈 시각은 현재보다 뒤여야 한다");
        }
        long performanceId = request.performanceId();
        String venueId = performances.findHallId(performanceId).orElse(null);
        int hallSeats = venueId == null ? 0 : seats.countSeats(venueId);
        if (hallSeats == 0) {
            throw new BusinessException(EventErrorCode.PERFORMANCE_NOT_REGISTERED);
        }
        int seatLimit = Math.min(Math.min(request.seatLimit(), properties.maxSeats()), hallSeats);
        List<Price> prices = priceParser.parse(performances.findPriceGuidance(performanceId)).tiers().stream()
                .map(t -> new Price(t.grade(), t.price()))
                .toList();

        // 이전 회차를 먼저 지운다. 같은 소유자의 동시 요청은 소유자 유니크 키가 하나만 통과시킨다
        Instant expiresAt = now.plus(properties.retention());
        Long replaced;
        long id;
        try {
            replaced =
                    sessions.findPracticeByOwnerForUpdate(request.ownerUserId()).orElse(null);
            if (replaced != null) {
                remove(replaced);
            }
            id = sessions.insert(
                    performanceId,
                    saleOpenAt.plus(properties.startAfterOpen()),
                    saleOpenAt,
                    prices,
                    request.admissionPerSecond(),
                    request.maxActiveUsers(),
                    now);
            sessions.markPractice(id, request.ownerUserId(), expiresAt, seatLimit);
        } catch (DuplicateKeyException | ConcurrencyFailureException e) {
            // 같은 소유자의 동시 생성: 유니크 키 충돌이거나 gap lock 교착(트랜잭션은 롤백된다). 호출자가 다시 시도한다
            throw new BusinessException(EventErrorCode.PRACTICE_CONFLICT);
        }
        SaleSession created = sessions.find(id).orElseThrow();
        SessionPayload payload = SessionPayload.of(created, kopis.zone(), now);
        outbox.append(EventTopicsConfig.SESSION_TOPIC, String.valueOf(id), "SessionCreated", payload);
        return PracticeSessionView.of(
                payload,
                new Practice(
                        request.ownerUserId(),
                        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                                OffsetDateTime.ofInstant(expiresAt, kopis.zone())),
                        seatLimit),
                replaced);
    }

    /** 오픈 여부와 관계없이 지운다. 일반 회차나 없는 회차는 SESSION_NOT_FOUND. */
    @Transactional
    public void delete(long id) {
        sessions.findPracticeExpiryForUpdate(id)
                .orElseThrow(() -> new BusinessException(EventErrorCode.SESSION_NOT_FOUND));
        remove(id);
    }

    /** 만료된 연습 회차를 지운다. 지운 수를 돌려준다. */
    @Transactional
    public int purgeExpired() {
        List<Long> expired = sessions.findExpiredPracticeForUpdate(clock.instant(), properties.purgeBatch());
        expired.forEach(this::remove);
        if (!expired.isEmpty()) {
            log.info("만료된 연습 회차 삭제 count={}", expired.size());
        }
        return expired.size();
    }

    private void remove(long id) {
        sessions.delete(id);
        seatMaps.evictAfterCommit(id);
        outbox.append(EventTopicsConfig.SESSION_TOPIC, String.valueOf(id), "SessionDeleted", Map.of("sessionId", id));
    }
}
