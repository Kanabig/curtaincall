package io.github.kanabig.curtaincall.reservation.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 회차 닫기. {@code session_stock} 행이 새 쓰기와 닫기 반영을 직렬화하는 지점이다. */
@Repository
public class SessionCloseRepository {

    private final JdbcTemplate jdbc;

    public SessionCloseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 회차 행의 상태. */
    public record SessionState(String status, boolean suspended) {}

    /** 회차 행을 공유 락으로 읽는다. 닫기 반영은 같은 행을 갱신하므로 이 트랜잭션이 끝날 때까지 기다린다. */
    public Optional<SessionState> lockShared(long sessionId) {
        return jdbc
                .query(
                        "SELECT status, suspended FROM session_stock WHERE session_id = ? FOR SHARE",
                        (rs, row) -> new SessionState(rs.getString("status"), rs.getBoolean("suspended")),
                        sessionId)
                .stream()
                .findFirst();
    }

    /**
     * 닫힌 회차로 표시한다. 재고를 만들기 전(PENDING)이면 표시만 하고, 재고가 만들어질 때 CLOSING이 된다. 버전 없이 닫아 CLOSED가 된 회차에 버전이 있는 닫기가 오면 완료를 다시
     * 알려야 하므로 CLOSING으로 되돌린다. closing_version은 늘어나기만 한다. MySQL은 대입을 왼쪽부터 적용하므로 status를 closing_version보다 먼저 둔다.
     */
    public void close(long sessionId, Long closingVersion, Instant now) {
        jdbc.update(
                "UPDATE session_stock SET suspended = TRUE, closing_at = COALESCE(closing_at, ?),"
                        + " status = IF(status = 'READY' OR (status = 'CLOSED' AND ? IS NOT NULL"
                        + " AND (closing_version IS NULL OR closing_version < ?)), 'CLOSING', status),"
                        + " closing_version = GREATEST(COALESCE(closing_version, ?), COALESCE(?, closing_version))"
                        + " WHERE session_id = ?",
                Timestamp.from(now),
                closingVersion,
                closingVersion,
                closingVersion,
                closingVersion,
                sessionId);
    }

    public List<Long> findClosing() {
        return jdbc.queryForList("SELECT session_id FROM session_stock WHERE status = 'CLOSING'", Long.class);
    }

    /** CLOSING 행을 배타 락으로 잡는다. 트랜잭션 안에서만 부른다. CLOSING이 아니면 비어 있다. */
    public Optional<ClosingSession> lockClosing(long sessionId) {
        return jdbc
                .query(
                        "SELECT closing_version FROM session_stock WHERE session_id = ? AND status = 'CLOSING' FOR UPDATE",
                        (rs, row) -> new ClosingSession((Long) rs.getObject("closing_version")),
                        sessionId)
                .stream()
                .findFirst();
    }

    public record ClosingSession(Long closingVersion) {}

    public void markClosed(long sessionId) {
        jdbc.update(
                "UPDATE session_stock SET status = 'CLOSED' WHERE session_id = ? AND status = 'CLOSING'", sessionId);
    }

    /** {@code since} 전에 닫혔는데 아직 CLOSING인 회차 수. */
    public long countClosingSince(Instant since) {
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM session_stock WHERE status = 'CLOSING' AND closing_at < ?",
                Long.class,
                Timestamp.from(since));
        return n == null ? 0 : n;
    }
}
