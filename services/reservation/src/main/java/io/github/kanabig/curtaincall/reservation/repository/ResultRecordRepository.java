package io.github.kanabig.curtaincall.reservation.repository;

import io.github.kanabig.curtaincall.reservation.entity.HoldStats;
import io.github.kanabig.curtaincall.reservation.entity.OrderHistoryEntry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** [RSV-12] 결과 조회용 기록. 주문 이력은 주문을 바꾸는 트랜잭션 안에서 남기고, 점유 집계는 모아서 더한다. */
@Repository
public class ResultRecordRepository {

    private final JdbcTemplate jdbc;

    public ResultRecordRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 주문의 사용자·회차는 orders 행에서 읽는다. 주문 행이 없으면 아무것도 남기지 않는다. */
    public void recordStatus(String orderId, String status, Instant at) {
        jdbc.update(
                "INSERT INTO order_status_history (order_id, user_id, session_id, status, occurred_at)"
                        + " SELECT order_id, user_id, session_id, ?, ? FROM orders WHERE order_id = ?",
                status,
                Timestamp.from(at),
                orderId);
    }

    /** 사용자 취소처럼 예매 상태로 남는 전이를 그 주문의 이력에 붙인다. */
    public void recordReservationStatus(String reservationId, String status, Instant at) {
        jdbc.update(
                "INSERT INTO order_status_history (order_id, user_id, session_id, status, occurred_at)"
                        + " SELECT order_id, user_id, session_id, ?, ? FROM reservation WHERE reservation_id = ?",
                status,
                Timestamp.from(at),
                reservationId);
    }

    public void recordStatuses(List<String> orderIds, String status, Instant at) {
        if (orderIds.isEmpty()) {
            return;
        }
        String marks = String.join(",", Collections.nCopies(orderIds.size(), "?"));
        Object[] args = new Object[orderIds.size() + 2];
        args[0] = status;
        args[1] = Timestamp.from(at);
        for (int i = 0; i < orderIds.size(); i++) {
            args[i + 2] = orderIds.get(i);
        }
        jdbc.update(
                "INSERT INTO order_status_history (order_id, user_id, session_id, status, occurred_at)"
                        + " SELECT order_id, user_id, session_id, ?, ? FROM orders WHERE order_id IN (" + marks + ")",
                args);
    }

    public List<OrderHistoryEntry> history(long sessionId) {
        return jdbc.query(
                "SELECT order_id, user_id, status, occurred_at FROM order_status_history WHERE session_id = ?"
                        + " ORDER BY order_id, id",
                (rs, i) -> new OrderHistoryEntry(
                        rs.getString("order_id"),
                        rs.getLong("user_id"),
                        rs.getString("status"),
                        rs.getTimestamp("occurred_at").toInstant()),
                sessionId);
    }

    /**
     * 집계를 더한다. 처음 시각은 더 이른 쪽을 남긴다. 회차가 판매 중이거나 닫히는 중일 때만 쓴다. 닫기가 끝났거나 지워진 회차에 늦게 도착한 집계가 행을 남기지 않게 한다.
     *
     * @return 쓰지 않았으면 false
     */
    public boolean addHoldStats(HoldStats delta) {
        return jdbc.update(
                        "INSERT INTO user_hold_stats (session_id, user_id, attempts, successes, conflicts, limit_exceeded,"
                                + " first_attempt_at, first_success_at) SELECT session_id, ?, ?, ?, ?, ?, ?, ?"
                                + " FROM session_stock WHERE session_id = ? AND status IN ('READY', 'CLOSING')"
                                + " ON DUPLICATE KEY UPDATE"
                                + " user_hold_stats.attempts = user_hold_stats.attempts + VALUES(attempts),"
                                + " user_hold_stats.successes = user_hold_stats.successes + VALUES(successes),"
                                + " user_hold_stats.conflicts = user_hold_stats.conflicts + VALUES(conflicts),"
                                + " user_hold_stats.limit_exceeded = user_hold_stats.limit_exceeded + VALUES(limit_exceeded),"
                                + " user_hold_stats.first_attempt_at ="
                                + " LEAST(user_hold_stats.first_attempt_at, VALUES(first_attempt_at)),"
                                + " user_hold_stats.first_success_at = CASE"
                                + " WHEN user_hold_stats.first_success_at IS NULL THEN VALUES(first_success_at)"
                                + " WHEN VALUES(first_success_at) IS NULL THEN user_hold_stats.first_success_at"
                                + " ELSE LEAST(user_hold_stats.first_success_at, VALUES(first_success_at)) END",
                        delta.userId(),
                        delta.attempts(),
                        delta.successes(),
                        delta.conflicts(),
                        delta.limitExceeded(),
                        Timestamp.from(delta.firstAttemptAt()),
                        delta.firstSuccessAt() == null ? null : Timestamp.from(delta.firstSuccessAt()),
                        delta.sessionId())
                > 0;
    }

    public List<HoldStats> holdStats(long sessionId) {
        return jdbc.query(
                "SELECT session_id, user_id, attempts, successes, conflicts, limit_exceeded, first_attempt_at,"
                        + " first_success_at FROM user_hold_stats WHERE session_id = ? ORDER BY user_id",
                (rs, i) -> {
                    Timestamp firstSuccess = rs.getTimestamp("first_success_at");
                    return new HoldStats(
                            rs.getLong("session_id"),
                            rs.getLong("user_id"),
                            rs.getInt("attempts"),
                            rs.getInt("successes"),
                            rs.getInt("conflicts"),
                            rs.getInt("limit_exceeded"),
                            rs.getTimestamp("first_attempt_at").toInstant(),
                            firstSuccess == null ? null : firstSuccess.toInstant());
                },
                sessionId);
    }
}
