package io.github.kanabig.curtaincall.round.repository;

import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import io.github.kanabig.curtaincall.round.domain.ResultOutcome;
import io.github.kanabig.curtaincall.round.domain.RoundSummary;
import io.github.kanabig.curtaincall.round.domain.RoundSummary.TopEntry;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.domain.UserResult;
import io.github.kanabig.curtaincall.round.domain.UserResult.HistoryEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** round_summary, round_result, bot_account. 결과는 라운드 행과 따로 보존한다(정리돼도 남는다). */
@Repository
public class ResultRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public ResultRepository(JdbcTemplate jdbc, ObjectMapper mapper, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(txManager);
    }

    public void recordBot(long userId, int botNo) {
        jdbc.update("INSERT IGNORE INTO bot_account (user_id, bot_no) VALUES (?, ?)", userId, botNo);
    }

    public Set<Long> botIds() {
        return new HashSet<>(jdbc.queryForList("SELECT user_id FROM bot_account", Long.class));
    }

    /**
     * 요약과 사용자 결과를 한 트랜잭션으로 바꿔 쓴다. 다시 집계해도 같은 행이 같은 값으로 남는다. {@code recollectAfter}가 있으면 그만큼 뒤에 다시 모을 대상으로 남긴다.
     */
    public void save(RoundSummary summary, List<UserResult> users, Duration recollectAfter) {
        tx.executeWithoutResult(status -> {
            long id = summary.roundId();
            jdbc.update("DELETE FROM round_result WHERE round_id = ?", id);
            jdbc.update("DELETE FROM round_summary WHERE round_id = ?", id);
            jdbc.update(
                    "INSERT INTO round_summary (round_id, scale, session_id, outcome, sale_open_at, sold_out_millis, user_count,"
                            + " bot_count, confirmed_count, refunded_count, cancelled_count, missed_count, reaction_json,"
                            + " top_json, in_progress_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id,
                    summary.scale().name(),
                    summary.sessionId(),
                    summary.outcome(),
                    time(summary.saleOpenAt()),
                    summary.soldOutMillis(),
                    summary.userCount(),
                    summary.botCount(),
                    summary.confirmedCount(),
                    summary.refundedCount(),
                    summary.cancelledCount(),
                    summary.missedCount(),
                    mapper.writeValueAsString(summary.reaction()),
                    mapper.writeValueAsString(summary.top()),
                    summary.inProgressCount());
            if (recollectAfter != null) {
                scheduleRecollect(id, recollectAfter);
            }
            for (UserResult r : users) {
                jdbc.update(
                        "INSERT INTO round_result (round_id, user_id, participant_no, outcome, queue_position, entered_at,"
                                + " admitted_at, first_attempt_at, first_hold_at, hold_attempts, hold_conflicts,"
                                + " payment_millis, history_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        r.userId(),
                        r.participantNo(),
                        r.outcome().name(),
                        r.queuePosition(),
                        time(r.enteredAt()),
                        time(r.admittedAt()),
                        time(r.firstAttemptAt()),
                        time(r.firstHoldAt()),
                        r.holdAttempts(),
                        r.holdConflicts(),
                        r.paymentMillis(),
                        mapper.writeValueAsString(r.history()));
            }
        });
    }

    /** DB 시각으로 {@code after} 뒤에 다시 모은다. null이면 더 모으지 않는다. */
    public void scheduleRecollect(long roundId, Duration after) {
        jdbc.update(
                "UPDATE round_summary SET recollect_at = TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))"
                        + " WHERE round_id = ?",
                after == null ? null : after.toNanos() / 1000,
                roundId);
    }

    /** 최근 {@code retain}개 라운드의 결과만 남긴다. */
    public int prune(int retain) {
        List<Long> cutoff = jdbc.queryForList(
                "SELECT round_id FROM round_summary ORDER BY round_id DESC LIMIT 1 OFFSET ?", Long.class, retain);
        if (cutoff.isEmpty()) {
            return 0;
        }
        jdbc.update("DELETE FROM round_result WHERE round_id <= ?", cutoff.get(0));
        return jdbc.update("DELETE FROM round_summary WHERE round_id <= ?", cutoff.get(0));
    }

    public Optional<RoundSummary> findSummary(long roundId) {
        return jdbc.query("SELECT * FROM round_summary WHERE round_id = ?", this::summary, roundId).stream()
                .findFirst();
    }

    public boolean hasSummary(long roundId) {
        Integer n =
                jdbc.queryForObject("SELECT COUNT(*) FROM round_summary WHERE round_id = ?", Integer.class, roundId);
        return n != null && n > 0;
    }

    public Optional<UserResult> findResult(long roundId, long userId) {
        return jdbc
                .query("SELECT * FROM round_result WHERE round_id = ? AND user_id = ?", this::result, roundId, userId)
                .stream()
                .findFirst();
    }

    private RoundSummary summary(ResultSet rs, int row) throws SQLException {
        long soldOut = rs.getLong("sold_out_millis");
        Long soldOutMillis = rs.wasNull() ? null : soldOut;
        return new RoundSummary(
                rs.getLong("round_id"),
                Scale.valueOf(rs.getString("scale")),
                rs.getLong("session_id"),
                rs.getString("outcome"),
                instant(rs, "sale_open_at"),
                soldOutMillis,
                rs.getInt("user_count"),
                rs.getInt("bot_count"),
                rs.getInt("confirmed_count"),
                rs.getInt("refunded_count"),
                rs.getInt("cancelled_count"),
                rs.getInt("missed_count"),
                rs.getInt("in_progress_count"),
                mapper.readValue(rs.getString("reaction_json"), ReactionProfile.class),
                mapper.readValue(rs.getString("top_json"), new TypeReference<List<TopEntry>>() {}));
    }

    private UserResult result(ResultSet rs, int row) throws SQLException {
        long position = rs.getLong("queue_position");
        Long queuePosition = rs.wasNull() ? null : position;
        long payment = rs.getLong("payment_millis");
        Long paymentMillis = rs.wasNull() ? null : payment;
        return new UserResult(
                rs.getLong("round_id"),
                rs.getLong("user_id"),
                rs.getInt("participant_no"),
                ResultOutcome.valueOf(rs.getString("outcome")),
                queuePosition,
                instant(rs, "entered_at"),
                instant(rs, "admitted_at"),
                instant(rs, "first_attempt_at"),
                instant(rs, "first_hold_at"),
                rs.getInt("hold_attempts"),
                rs.getInt("hold_conflicts"),
                paymentMillis,
                mapper.readValue(rs.getString("history_json"), new TypeReference<List<HistoryEntry>>() {}));
    }

    private static LocalDateTime time(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
