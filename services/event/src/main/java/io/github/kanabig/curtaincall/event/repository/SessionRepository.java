package io.github.kanabig.curtaincall.event.repository;

import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.entity.SaleSession.Lifecycle;
import io.github.kanabig.curtaincall.event.entity.SaleSession.Price;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class SessionRepository {

    private static final String SELECT =
            "SELECT s.id, s.performance_id, p.mt13id, s.start_at, s.sale_open_at, s.admission_per_second,"
                    + " s.max_active_users, s.lifecycle, s.closing_version FROM session s"
                    + " JOIN sale_performance sp ON sp.id = s.performance_id"
                    + " JOIN performance p ON p.mt20id = sp.mt20id";

    private static final String NOT_DELETED = " AND s.lifecycle <> 'DELETED'";

    public record CreationKey(long sessionId, String requestHash) {}

    private final JdbcTemplate jdbc;

    public SessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(
            long performanceId,
            Instant startAt,
            Instant saleOpenAt,
            List<Price> prices,
            int admissionPerSecond,
            int maxActiveUsers,
            String clientKey,
            String requestHash,
            Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        Timestamp ts = Timestamp.from(now);
        jdbc.update(
                con -> {
                    var ps = con.prepareStatement(
                            "INSERT INTO session (performance_id, start_at, sale_open_at, admission_per_second,"
                                    + " max_active_users, client_key, request_hash, created_at, updated_at)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            java.sql.Statement.RETURN_GENERATED_KEYS);
                    ps.setLong(1, performanceId);
                    ps.setTimestamp(2, Timestamp.from(startAt));
                    ps.setTimestamp(3, Timestamp.from(saleOpenAt));
                    ps.setInt(4, admissionPerSecond);
                    ps.setInt(5, maxActiveUsers);
                    ps.setString(6, clientKey);
                    ps.setString(7, requestHash);
                    ps.setTimestamp(8, ts);
                    ps.setTimestamp(9, ts);
                    return ps;
                },
                keys);
        long id = keys.getKey().longValue();
        insertPrices(id, prices);
        return id;
    }

    /** 행을 잠그고 읽는다. 수정·삭제·닫기가 상태 판단과 같은 트랜잭션에서 일어나야 하므로 FOR UPDATE다. 삭제한 회차는 없는 것으로 본다. */
    public Optional<SaleSession> findForUpdate(long id) {
        return find(id, NOT_DELETED + " FOR UPDATE OF s");
    }

    public Optional<SaleSession> find(long id) {
        return find(id, NOT_DELETED);
    }

    /** 같은 생성 키의 재요청에는 그 사이 삭제한 회차도 돌려준다. */
    public Optional<SaleSession> findIncludingDeleted(long id) {
        return find(id, "");
    }

    public Optional<CreationKey> findByClientKey(String clientKey) {
        return jdbc
                .query(
                        "SELECT id, request_hash FROM session WHERE client_key = ?",
                        (rs, i) -> new CreationKey(rs.getLong("id"), rs.getString("request_hash")),
                        clientKey)
                .stream()
                .findFirst();
    }

    private Optional<SaleSession> find(long id, String suffix) {
        return jdbc
                .query(
                        SELECT + " WHERE s.id = ?" + suffix,
                        (rs, i) -> new SaleSession(
                                rs.getLong("id"),
                                rs.getLong("performance_id"),
                                rs.getString("mt13id"),
                                rs.getTimestamp("start_at").toInstant(),
                                rs.getTimestamp("sale_open_at").toInstant(),
                                List.of(),
                                rs.getInt("admission_per_second"),
                                rs.getInt("max_active_users"),
                                Lifecycle.valueOf(rs.getString("lifecycle")),
                                rs.getInt("closing_version")),
                        id)
                .stream()
                .findFirst()
                .map(s -> new SaleSession(
                        s.id(),
                        s.performanceId(),
                        s.venueId(),
                        s.startAt(),
                        s.saleOpenAt(),
                        prices(id),
                        s.admissionPerSecond(),
                        s.maxActiveUsers(),
                        s.lifecycle(),
                        s.closingVersion()));
    }

    /** 공연의 아직 시작 전인 회차(판매 중지 회차 포함). 시작 시각순이고 가격표를 함께 읽는다. */
    public List<SaleSession> findUpcoming(long performanceId, Instant now) {
        List<SaleSession> sessions = jdbc.query(
                SELECT + " WHERE s.performance_id = ? AND s.start_at > ?" + NOT_DELETED + " ORDER BY s.start_at, s.id",
                (rs, i) -> new SaleSession(
                        rs.getLong("id"),
                        rs.getLong("performance_id"),
                        rs.getString("mt13id"),
                        rs.getTimestamp("start_at").toInstant(),
                        rs.getTimestamp("sale_open_at").toInstant(),
                        List.of(),
                        rs.getInt("admission_per_second"),
                        rs.getInt("max_active_users"),
                        Lifecycle.valueOf(rs.getString("lifecycle")),
                        rs.getInt("closing_version")),
                performanceId,
                Timestamp.from(now));
        if (sessions.isEmpty()) {
            return sessions;
        }
        java.util.Map<Long, List<Price>> byId = new java.util.HashMap<>();
        jdbc.query(
                "SELECT session_id, grade, price FROM session_price WHERE session_id IN ("
                        + "?,".repeat(sessions.size() - 1) + "?) ORDER BY price DESC, grade",
                rs -> {
                    byId.computeIfAbsent(rs.getLong(1), k -> new java.util.ArrayList<>())
                            .add(new Price(rs.getString(2), rs.getInt(3)));
                },
                sessions.stream().map(SaleSession::id).toArray());
        return sessions.stream()
                .map(s -> new SaleSession(
                        s.id(),
                        s.performanceId(),
                        s.venueId(),
                        s.startAt(),
                        s.saleOpenAt(),
                        byId.getOrDefault(s.id(), List.of()),
                        s.admissionPerSecond(),
                        s.maxActiveUsers(),
                        s.lifecycle(),
                        s.closingVersion()))
                .toList();
    }

    private List<Price> prices(long sessionId) {
        return jdbc.query(
                "SELECT grade, price FROM session_price WHERE session_id = ? ORDER BY price DESC, grade",
                (rs, i) -> new Price(rs.getString(1), rs.getInt(2)),
                sessionId);
    }

    /** 일정과 운영 값을 바꾸고, prices가 null이 아니면 가격표를 통째로 바꾼다. */
    public void update(SaleSession session, List<Price> prices, Instant now) {
        jdbc.update(
                "UPDATE session SET start_at = ?, sale_open_at = ?, admission_per_second = ?, max_active_users = ?,"
                        + " updated_at = ? WHERE id = ?",
                Timestamp.from(session.startAt()),
                Timestamp.from(session.saleOpenAt()),
                session.admissionPerSecond(),
                session.maxActiveUsers(),
                Timestamp.from(now),
                session.id());
        if (prices != null) {
            jdbc.update("DELETE FROM session_price WHERE session_id = ?", session.id());
            insertPrices(session.id(), prices);
        }
    }

    /** ON_SALE 회차를 CLOSING으로 바꾼다. 행을 잠그고 상태를 확인한 뒤에 부른다. */
    public void close(long id, Instant now) {
        jdbc.update(
                "UPDATE session SET lifecycle = 'CLOSING', closing_version = closing_version + 1, updated_at = ?"
                        + " WHERE id = ?",
                Timestamp.from(now),
                id);
    }

    /** CLOSING이고 닫기 버전이 같을 때만 CLOSED로 바꾼다. 바꿨으면 true. */
    public boolean markClosed(long id, long closingVersion, Instant now) {
        return jdbc.update(
                        "UPDATE session SET lifecycle = 'CLOSED', updated_at = ?"
                                + " WHERE id = ? AND lifecycle = 'CLOSING' AND closing_version = ?",
                        Timestamp.from(now),
                        id,
                        closingVersion)
                == 1;
    }

    /** 행은 남긴다. 생성 키 재요청이 새 회차를 만들지 않게 한다. */
    public void markDeleted(long id, Instant now) {
        jdbc.update("UPDATE session SET lifecycle = 'DELETED', updated_at = ? WHERE id = ?", Timestamp.from(now), id);
    }

    private void insertPrices(long sessionId, List<Price> prices) {
        jdbc.batchUpdate(
                "INSERT INTO session_price (session_id, grade, price) VALUES (?, ?, ?)",
                prices,
                prices.size(),
                (ps, p) -> {
                    ps.setLong(1, sessionId);
                    ps.setString(2, p.grade());
                    ps.setInt(3, p.price());
                });
    }
}
