package io.github.kanabig.curtaincall.reservation.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 삭제된 회차의 재고·주문 기록 정리(RND-8). session_stock의 DELETING 행이 정리 대기열이다. */
@Repository
public class SessionCleanupRepository {

    /** 회차 단위로 지우는 테이블. 예매는 주문보다 먼저 지운다. */
    public enum Target {
        RESERVATION("reservation"),
        ORDERS("orders"),
        ORDER_STATUS_HISTORY("order_status_history"),
        USER_HOLD_STATS("user_hold_stats"),
        USER_SESSION_QUOTA("user_session_quota"),
        SEAT_INVENTORY("seat_inventory");

        private final String table;

        Target(String table) {
            this.table = table;
        }
    }

    private final JdbcTemplate jdbc;

    public SessionCleanupRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 정리할 시각이 된 DELETING 회차 하나를 잡는다. 잡은 회차는 다음 시도 시각을 임대 만료 시각으로 민다. 트랜잭션 안에서 호출해야 한다. */
    public Optional<Long> claimNextDeleting(Instant now, Instant leaseUntil) {
        List<Long> due = jdbc.queryForList(
                "SELECT session_id FROM session_stock WHERE status = 'DELETING' AND next_attempt_at <= ?"
                        + " ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED",
                Long.class,
                Timestamp.from(now));
        if (due.isEmpty()) {
            return Optional.empty();
        }
        postpone(due.get(0), leaseUntil);
        return Optional.of(due.get(0));
    }

    public void postpone(long sessionId, Instant nextAttemptAt) {
        jdbc.update(
                "UPDATE session_stock SET next_attempt_at = ? WHERE session_id = ? AND status = 'DELETING'",
                Timestamp.from(nextAttemptAt),
                sessionId);
    }

    /** 진행 중 주문 때문에 정리를 미룬다. 미룬 횟수를 하나 올리고 올라간 횟수를 돌려준다. 이미 정리됐으면 0. */
    public int postponeInFlight(long sessionId, Instant nextAttemptAt) {
        int updated = jdbc.update(
                "UPDATE session_stock SET next_attempt_at = ?, cleanup_postponed = cleanup_postponed + 1"
                        + " WHERE session_id = ? AND status = 'DELETING'",
                Timestamp.from(nextAttemptAt),
                sessionId);
        if (updated == 0) {
            return 0;
        }
        Integer count = jdbc.queryForObject(
                "SELECT cleanup_postponed FROM session_stock WHERE session_id = ?", Integer.class, sessionId);
        return count == null ? 0 : count;
    }

    /** 미룬 횟수가 {@code threshold} 이상인 채 정리를 기다리는 회차 수. */
    public long countStuck(int threshold) {
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM session_stock WHERE status = 'DELETING' AND cleanup_postponed >= ?",
                Long.class,
                threshold);
        return n == null ? 0 : n;
    }

    /**
     * 아직 끝나지 않은 일이 있는가: 결제·환불 중인 주문, 환불 중인 예매, 주문으로 이어질 수 있는 만료 전 점유. 있으면 지우지 않고 다음 주기에 다시 본다.
     */
    public boolean hasInFlight(long sessionId, Instant now) {
        Integer n = jdbc.queryForObject(
                "SELECT"
                        + " EXISTS (SELECT 1 FROM orders WHERE session_id = ?"
                        + "   AND status IN ('PENDING_PAYMENT', 'PAYMENT_REQUESTED', 'REFUNDING'))"
                        + " OR EXISTS (SELECT 1 FROM reservation WHERE session_id = ? AND status = 'CANCEL_REQUESTED')"
                        + " OR EXISTS (SELECT 1 FROM seat_inventory WHERE session_id = ? AND status = 'HELD'"
                        + "   AND expires_at > ?)",
                Integer.class,
                sessionId,
                sessionId,
                sessionId,
                Timestamp.from(now));
        return n != null && n == 1;
    }

    /** 회차의 행을 최대 {@code limit}개 지운다. 청크마다 자체 트랜잭션이라 락을 오래 잡지 않는다. */
    public int deleteChunk(Target target, long sessionId, int limit) {
        return jdbc.update("DELETE FROM " + target.table + " WHERE session_id = ? LIMIT " + limit, sessionId);
    }

    /** 정리를 마친 회차를 DELETED로 바꾼다. 행은 마커로 남아 뒤늦은 Created·Updated가 재고를 되살리지 못하게 한다. */
    public boolean finish(long sessionId) {
        return jdbc.update(
                        "UPDATE session_stock SET status = 'DELETED', deleted_at = NOW(6)"
                                + " WHERE session_id = ? AND status = 'DELETING'",
                        sessionId)
                == 1;
    }

    /** {@code olderThan} 전에 마커가 된 DELETED 행을 최대 {@code limit}개 지운다. */
    public int deleteMarkers(Instant olderThan, int limit) {
        return jdbc.update(
                "DELETE FROM session_stock WHERE status = 'DELETED' AND deleted_at < ? LIMIT " + limit,
                Timestamp.from(olderThan));
    }

    /** 만든 지 {@code olderThan}이 지난 멱등 키를 최대 {@code limit}개 지운다. */
    public int deleteIdempotencyKeys(Instant olderThan, int limit) {
        return jdbc.update(
                "DELETE FROM idempotency_key WHERE created_at < ? LIMIT " + limit, Timestamp.from(olderThan));
    }
}
