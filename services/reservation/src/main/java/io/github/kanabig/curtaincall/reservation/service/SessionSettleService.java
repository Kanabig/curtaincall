package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.outbox.relay.OutboxWriter;
import io.github.kanabig.curtaincall.reservation.config.OrderTopicsConfig;
import io.github.kanabig.curtaincall.reservation.repository.SessionCleanupRepository;
import io.github.kanabig.curtaincall.reservation.repository.SessionCloseRepository;
import io.github.kanabig.curtaincall.reservation.repository.SessionCloseRepository.ClosingSession;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 닫힌(CLOSING) 회차에 진행 중인 일이 없어지면 CLOSED로 바꾸고 {@code SessionSettled}를 outbox로 낸다. 닫힌 뒤에는 새 일이 생기지 않으므로({@link SessionFence})
 * 한 번 없어진 진행 중 일은 다시 생기지 않는다. 결제 응답 처리에서 바로 판정하지 않고 주기로만 판정한다. 주문을 잠근 채 회차 행을 잠그면 잠금 순서가 뒤집힌다.
 */
@Service
public class SessionSettleService {

    private static final Logger log = LoggerFactory.getLogger(SessionSettleService.class);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final SessionCloseRepository sessions;
    private final SessionCleanupRepository cleanup;
    private final HoldStatsRecorder statsRecorder;
    private final OutboxWriter outbox;
    private final TransactionTemplate tx;
    private final Clock clock;

    public SessionSettleService(
            SessionCloseRepository sessions,
            SessionCleanupRepository cleanup,
            HoldStatsRecorder statsRecorder,
            OutboxWriter outbox,
            TransactionTemplate tx,
            Clock clock) {
        this.sessions = sessions;
        this.cleanup = cleanup;
        this.statsRecorder = statsRecorder;
        this.outbox = outbox;
        this.tx = tx;
        this.clock = clock;
    }

    /** @return 이번에 CLOSED가 된 회차 수 */
    public int settleDue() {
        List<Long> closing = sessions.findClosing();
        if (closing.isEmpty()) {
            return 0;
        }
        // CLOSED 뒤의 집계는 버려지므로 모아 둔 것을 먼저 쓴다. 다른 인스턴스의 버퍼는 알 수 없다
        statsRecorder.flush();
        int settled = 0;
        for (long sessionId : closing) {
            try {
                if (settle(sessionId)) {
                    settled++;
                }
            } catch (RuntimeException e) {
                log.warn("회차 닫기 완료 판정에 실패했다. 다음 주기에 다시 한다: sessionId={}", sessionId, e);
            }
        }
        return settled;
    }

    private boolean settle(long sessionId) {
        Boolean done = tx.execute(status -> {
            ClosingSession session = sessions.lockClosing(sessionId).orElse(null);
            if (session == null || cleanup.hasInFlight(sessionId, clock.instant())) {
                return false;
            }
            sessions.markClosed(sessionId);
            // 버전 없는 닫기(SessionSuspended)에는 답할 상대가 없다
            if (session.closingVersion() != null) {
                outbox.append(
                        OrderTopicsConfig.SESSION_TOPIC,
                        String.valueOf(sessionId),
                        "SessionSettled",
                        settledPayload(
                                sessionId,
                                session.closingVersion(),
                                OffsetDateTime.now(clock.withZone(KST)).truncatedTo(ChronoUnit.MILLIS)));
            }
            log.info("닫힌 회차에 진행 중인 일이 없다: sessionId={}", sessionId);
            return true;
        });
        return Boolean.TRUE.equals(done);
    }

    static Map<String, Object> settledPayload(long sessionId, long closingVersion, OffsetDateTime settledAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", sessionId);
        payload.put("closingVersion", closingVersion);
        payload.put("settledAt", settledAt.toString());
        return payload;
    }
}
