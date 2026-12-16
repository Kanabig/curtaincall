package io.github.kanabig.curtaincall.reservation.repository;

import io.github.kanabig.curtaincall.reservation.entity.FailureCodes;
import io.github.kanabig.curtaincall.reservation.entity.Order;
import io.github.kanabig.curtaincall.reservation.entity.OrderStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class OrderRepository {

    private static final TypeReference<List<Long>> LONGS = new TypeReference<>() {};
    private static final String COLUMNS = "order_id, hold_id, user_id, session_id, seat_ids, amount, status,"
            + " hold_expires_at, card_token, payment_id, command_sent_count, failure_code, payment_started_at";

    private final JdbcTemplate jdbc;
    private final ResultRecordRepository history;
    private final ObjectMapper objectMapper;
    private final RowMapper<Order> mapper = this::map;

    public OrderRepository(JdbcTemplate jdbc, ResultRecordRepository history, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.history = history;
        this.objectMapper = objectMapper;
    }

    public void insert(Order order) {
        jdbc.update(
                "INSERT INTO orders (order_id, hold_id, user_id, session_id, seat_ids, amount, status, hold_expires_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                order.orderId(),
                order.holdId(),
                order.userId(),
                order.sessionId(),
                json(order.seatIds()),
                order.amount(),
                order.status().name(),
                Timestamp.from(order.holdExpiresAt()));
        history.recordStatus(order.orderId(), order.status().name(), Instant.now());
    }

    public Optional<Order> find(String orderId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE order_id = ?", mapper, orderId).stream()
                .findFirst();
    }

    /** 주문 행을 잠그고 읽는다. 주문을 바꾸는 모든 경로가 이 락으로 직렬화된다. */
    public Optional<Order> lock(String orderId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE order_id = ? FOR UPDATE", mapper, orderId).stream()
                .findFirst();
    }

    public boolean existsByHold(String holdId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE hold_id = ?", Integer.class, holdId);
        return count != null && count > 0;
    }

    /** 현재 상태가 {@code from}일 때만 바꾼다. 바뀌지 않았으면 false. */
    public boolean transition(String orderId, OrderStatus from, OrderStatus to, Instant now) {
        from.requireTransitionTo(to);
        boolean changed = jdbc.update(
                        "UPDATE orders SET status = ?, updated_at = ? WHERE order_id = ? AND status = ?",
                        to.name(),
                        Timestamp.from(now),
                        orderId,
                        from.name())
                == 1;
        if (changed) {
            history.recordStatus(orderId, to.name(), now);
        }
        return changed;
    }

    /** 결제를 시작한다. 첫 명령을 보낸 것으로 센다. */
    public boolean startPayment(String orderId, String cardToken, Instant now, Instant nextResendAt) {
        boolean started = jdbc.update(
                        "UPDATE orders SET status = ?, card_token = ?, command_sent_count = 1, next_resend_at = ?,"
                                + " payment_started_at = ?, updated_at = ? WHERE order_id = ? AND status = ?",
                        OrderStatus.PAYMENT_REQUESTED.name(),
                        cardToken,
                        Timestamp.from(nextResendAt),
                        Timestamp.from(now),
                        Timestamp.from(now),
                        orderId,
                        OrderStatus.PENDING_PAYMENT.name())
                == 1;
        if (started) {
            history.recordStatus(orderId, OrderStatus.PAYMENT_REQUESTED.name(), now);
        }
        return started;
    }

    /** 명령을 다시 보냈다고 기록한다. {@code nextResendAt}이 null이면 더 보내지 않는다. */
    public void recordResend(String orderId, Instant nextResendAt, Instant now) {
        jdbc.update(
                "UPDATE orders SET command_sent_count = command_sent_count + 1, next_resend_at = ?, updated_at = ?"
                        + " WHERE order_id = ?",
                nextResendAt == null ? null : Timestamp.from(nextResendAt),
                Timestamp.from(now),
                orderId);
    }

    /** 다음 재전송 시각만 바꾼다. null이면 더 보내지 않는다. 호출하는 쪽이 주문 행을 이미 잠갔다. */
    public void scheduleResend(String orderId, Instant nextResendAt) {
        jdbc.update(
                "UPDATE orders SET next_resend_at = ? WHERE order_id = ?",
                nextResendAt == null ? null : Timestamp.from(nextResendAt),
                orderId);
    }

    /** 주문이 실패로 끝난 사유를 남긴다. 상태를 FAILED로 옮긴 같은 트랜잭션에서 부른다. */
    public void recordFailure(String orderId, String failureCode) {
        jdbc.update("UPDATE orders SET failure_code = ? WHERE order_id = ?", failureCode, orderId);
    }

    /** 결제가 끝나 응답을 더 기다리지 않는다. 호출하는 쪽이 주문 행을 이미 잠갔다. */
    public void completePayment(String orderId, String paymentId) {
        jdbc.update("UPDATE orders SET payment_id = ?, next_resend_at = NULL WHERE order_id = ?", paymentId, orderId);
    }

    /** 재전송 시각이 지난 {@code status} 주문을 잠그고 가져온다. 다른 인스턴스가 잡은 행은 건너뛴다. */
    public List<Order> lockResendDue(OrderStatus status, Instant now, int limit) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM orders WHERE status = ? AND next_resend_at <= ?"
                        + " ORDER BY next_resend_at LIMIT ? FOR UPDATE SKIP LOCKED",
                mapper,
                status.name(),
                Timestamp.from(now),
                limit);
    }

    /**
     * 점유가 만료된 채 결제를 시작하지 않은 주문을 잠그고 만료로 바꾼다. 최대 {@code limit}건.
     *
     * <p>범위 UPDATE는 보조 인덱스 항목을 먼저 잠그고 주문 행으로 가는데, 결제 시작은 주문 행을 먼저 잠그고 같은 보조 인덱스 항목을 바꾸므로 잠금 순서가
     * 반대라 교착이 난다. 다른 트랜잭션이 잡은 행은 건너뛰고 다음 주기에 다시 본다.
     */
    public int expirePending(Instant now, int limit) {
        List<String> ids = jdbc.queryForList(
                "SELECT order_id FROM orders WHERE status = ? AND hold_expires_at < ?"
                        + " ORDER BY hold_expires_at, order_id LIMIT ? FOR UPDATE SKIP LOCKED",
                String.class,
                OrderStatus.PENDING_PAYMENT.name(),
                Timestamp.from(now),
                limit);
        if (ids.isEmpty()) {
            return 0;
        }
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args =
                new ArrayList<>(List.of(OrderStatus.EXPIRED.name(), FailureCodes.HOLD_EXPIRED, Timestamp.from(now)));
        args.addAll(ids);
        args.add(OrderStatus.PENDING_PAYMENT.name());
        int expired = jdbc.update(
                "UPDATE orders SET status = ?, failure_code = ?, updated_at = ? WHERE order_id IN (" + marks
                        + ") AND status = ?",
                args.toArray());
        history.recordStatuses(ids, OrderStatus.EXPIRED.name(), now);
        return expired;
    }

    public int countByStatus(OrderStatus status) {
        Integer count =
                jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE status = ?", Integer.class, status.name());
        return count == null ? 0 : count;
    }

    /** 확정된 예매 행을 만든다. 주문당 하나(order_id UNIQUE)라 같은 주문을 두 번 확정하면 예외다. */
    public void insertReservation(String reservationId, Order order, Instant now) {
        jdbc.update(
                "INSERT INTO reservation (reservation_id, order_id, user_id, session_id, seat_ids, amount, status,"
                        + " created_at) VALUES (?, ?, ?, ?, ?, ?, 'CONFIRMED', ?)",
                reservationId,
                order.orderId(),
                order.userId(),
                order.sessionId(),
                json(order.seatIds()),
                order.amount(),
                Timestamp.from(now));
    }

    private Order map(ResultSet rs, int row) throws SQLException {
        return new Order(
                rs.getString("order_id"),
                rs.getString("hold_id"),
                rs.getLong("user_id"),
                rs.getLong("session_id"),
                parse(rs.getString("seat_ids")),
                rs.getLong("amount"),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("hold_expires_at").toInstant(),
                rs.getString("card_token"),
                rs.getString("payment_id"),
                rs.getInt("command_sent_count"),
                rs.getString("failure_code"),
                instant(rs.getTimestamp("payment_started_at")));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private String json(List<Long> seatIds) {
        try {
            return objectMapper.writeValueAsString(seatIds);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Long> parse(String json) {
        try {
            return objectMapper.readValue(json, LONGS);
        } catch (JacksonException e) {
            throw new IllegalStateException("seat_ids를 읽을 수 없다: " + json, e);
        }
    }
}
