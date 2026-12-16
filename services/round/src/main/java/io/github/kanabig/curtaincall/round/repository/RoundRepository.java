package io.github.kanabig.curtaincall.round.repository;

import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * round 테이블. 시각 판단은 앱이 아니라 DB 시각({@code CURRENT_TIMESTAMP(6)})으로 한다. 재시작이나 앱 시계 차이와 무관하게 같은 기준으로 이어 가려는 것이다. 전이는 {@code WHERE id AND phase}가
 * 걸린 UPDATE이고 반영된 행이 있을 때만 true다.
 */
@Repository
public class RoundRepository {

    private static final String COLUMNS =
            "id, scale, phase, phase_ends_at, sale_open_at, session_id, outcome, sold_out_at, reaction_profile, session_key";
    /** 끝난 라운드의 결과를 모으는 기간. 회차 정리의 {@code collectGrace}는 이보다 짧을 수 없다. */
    public static final Duration COLLECT_WINDOW = Duration.ofHours(1);

    private static final int DEADLOCK_RETRIES = 3;
    private static final RowMapper<Round> MAPPER = RoundRepository::map;

    private final JdbcTemplate jdbc;

    public RoundRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 크기별로 끝나지 않은 라운드. 유니크 제약 때문에 크기마다 최대 하나다. */
    public Optional<Round> findActive(Scale scale) {
        return jdbc
                .query("SELECT " + COLUMNS + " FROM round WHERE active_slot = 1 AND scale = ?", MAPPER, scale.name())
                .stream()
                .findFirst();
    }

    /** DB 시각 기준으로 현재 단계의 종료 시각이 지났는가. */
    public boolean isDue(long id) {
        Integer due = jdbc.queryForObject(
                "SELECT phase_ends_at <= CURRENT_TIMESTAMP(6) FROM round WHERE id = ?", Integer.class, id);
        return due != null && due == 1;
    }

    /** 오픈 시각이 DB 시각보다 최소 {@code marginMillis} 뒤인가. */
    public boolean opensAfter(long id, long marginMillis) {
        Integer ahead = jdbc.queryForObject(
                "SELECT sale_open_at > TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)) FROM round WHERE id = ?",
                Integer.class,
                marginMillis * 1000,
                id);
        return ahead != null && ahead == 1;
    }

    /**
     * 대기실을 연다. 끝나지 않은 라운드가 있으면 유니크 제약이 막아 empty. 오픈 시각 = 대기실 종료 시각.
     */
    public Optional<Round> createWaiting(Scale scale, long waitingMillis) {
        // 같은 유니크 키로 동시에 넣으면 InnoDB가 한쪽을 교착으로 되돌린다. 되돌려진 쪽은 다시 넣어 중복 키로 끝나게 한다
        for (int attempt = 0; ; attempt++) {
            try {
                return insertWaiting(scale, waitingMillis);
            } catch (DuplicateKeyException e) {
                return Optional.empty();
            } catch (PessimisticLockingFailureException e) {
                if (attempt >= DEADLOCK_RETRIES) {
                    throw e;
                }
            }
        }
    }

    private Optional<Round> insertWaiting(Scale scale, long waitingMillis) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO round (scale, phase, phase_ends_at, sale_open_at) VALUES (?, 'WAITING',"
                                    + " TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)),"
                                    + " TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)))",
                            Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, scale.name());
                    ps.setLong(2, waitingMillis * 1000);
                    ps.setLong(3, waitingMillis * 1000);
                    return ps;
                },
                keys);
        return find(keys.getKey().longValue());
    }

    public Optional<Round> find(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM round WHERE id = ?", MAPPER, id).stream()
                .findFirst();
    }

    /** 회차 생성 키. 없으면 만들어 저장한다. 생성 요청을 보내기 전에 불러 두어야 응답을 잃어도 회차를 찾을 수 있다. */
    public String ensureSessionKey(long id) {
        jdbc.update(
                "UPDATE round SET session_key = ? WHERE id = ? AND session_key IS NULL",
                UUID.randomUUID().toString(),
                id);
        return jdbc.queryForObject("SELECT session_key FROM round WHERE id = ?", String.class, id);
    }

    /** 대기실 행에 회차를 붙인다. 아직 WAITING이고 회차가 비었을 때만. */
    public boolean attachSession(long id, long sessionId) {
        return jdbc.update(
                        "UPDATE round SET session_id = ? WHERE id = ? AND phase = 'WAITING' AND session_id IS NULL",
                        sessionId,
                        id)
                == 1;
    }

    /** {@code from}에 있을 때만 {@code to}로 옮기고 현재 시각 + durationMillis를 단계 종료 시각으로 둔다. */
    public boolean transition(long id, Phase from, Phase to, long durationMillis) {
        return jdbc.update(
                        "UPDATE round SET phase = ?, phase_ends_at = TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)),"
                                + " sold_out_at = IF(? = 'SOLD_OUT', CURRENT_TIMESTAMP(6), sold_out_at)"
                                + " WHERE id = ? AND phase = ?",
                        to.name(),
                        durationMillis * 1000,
                        to.name(),
                        id,
                        from.name())
                == 1;
    }

    /** 오픈 단계는 오픈 시각부터 최대 길이까지다. 대기실 → 오픈 전이에서 쓴다. */
    public boolean transitionToOpen(long id, long openMillis) {
        return jdbc.update(
                        "UPDATE round SET phase = 'OPEN', phase_ends_at = TIMESTAMPADD(MICROSECOND, ?, sale_open_at)"
                                + " WHERE id = ? AND phase = 'WAITING' AND session_id IS NOT NULL",
                        openMillis * 1000,
                        id)
                == 1;
    }

    /** 끝낸다. 끝난 라운드는 active_slot을 비워 다음 라운드를 만들 수 있게 한다. outcome은 처음 정한 값을 유지한다. */
    public boolean end(long id, Phase from, String outcome) {
        return jdbc.update(
                        "UPDATE round SET phase = 'ENDED', active_slot = NULL, ended_at = CURRENT_TIMESTAMP(6),"
                                + " outcome = COALESCE(outcome, ?) WHERE id = ? AND phase = ?",
                        outcome,
                        id,
                        from.name())
                == 1;
    }

    /** 결과 등 후속 단계로 옮기면서 결과 구분을 남긴다(이미 있으면 유지). */
    public boolean transitionWithOutcome(long id, Phase from, Phase to, long durationMillis, String outcome) {
        return jdbc.update(
                        "UPDATE round SET phase = ?, phase_ends_at = TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)),"
                                + " outcome = COALESCE(outcome, ?) WHERE id = ? AND phase = ?",
                        to.name(),
                        durationMillis * 1000,
                        outcome,
                        id,
                        from.name())
                == 1;
    }

    /** 결과 단계에 들어가 {@code delayMillis}가 지났는가. 결과 단계가 {@code resultMillis}로 시작했다고 보고 DB 시각으로 계산한다. */
    public boolean resultSettled(long id, long resultMillis, long delayMillis) {
        Integer settled = jdbc.queryForObject(
                "SELECT phase_ends_at <= TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)) FROM round WHERE id = ?",
                Integer.class,
                (resultMillis - delayMillis) * 1000,
                id);
        return settled != null && settled == 1;
    }

    /** 결과를 아직 모으지 못한 라운드(결과 단계이거나 방금 끝났고 회차가 있는 것, 실패한 라운드 제외) 중 다시 조회할 시각이 된 것. 한 번도 실패하지 않은 것부터, 그다음은 오래 기다린 것부터. */
    public List<Round> findUncollected(int limit) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM round r WHERE phase IN ('RESULT', 'ENDED') AND session_id IS NOT NULL"
                        + " AND (collect_retry_at IS NULL OR collect_retry_at <= CURRENT_TIMESTAMP(6))"
                        + " AND outcome IS NOT NULL AND outcome <> 'FAILED'"
                        + " AND (phase = 'RESULT' OR ended_at > TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)))"
                        + " AND NOT EXISTS (SELECT 1 FROM round_summary s WHERE s.round_id = r.id)"
                        + " ORDER BY collect_retry_at, id LIMIT ?",
                MAPPER,
                -COLLECT_WINDOW.toSeconds(),
                limit);
    }

    /**
     * 회차를 지울 끝난 라운드를 오래된 순으로 고른다. 두 종류다.
     *
     * <p>회차 ID가 있는 것: 최근 {@code keep}개는 제외하고, 결과를 다 모았거나 더 모을 수 없는 것(실패, 끝난 지 {@code graceMillis} 경과)만. 결제 중이던 참가자가 있어 다시 모을 라운드는 끝난 지 {@code recollectWindowMillis}가 지날 때까지 남긴다. 진행 중인 라운드는 세지 않는다. 세면
     * 다음 대기실이 열려야 오래된 라운드가 밀려나 라운드가 끝난 시점에는 새로 생기는 대상이 없다. 끝난 라운드만 세면 라운드가 끝나는 순간 {@code keep}개 밖으로 밀려나는 라운드가 생긴다. 진행 중인 라운드의 회차는
     * {@code phase = 'ENDED'} 조건이 지킨다.
     *
     * <p>생성 키만 있는 것: 회차가 만들어졌는지 모르므로 남길 이유가 없다. 다만 event는 오픈 시각이 지난 생성 요청을 거절하므로, 오픈 시각에서 {@code createMarginMillis}가 지난 뒤에 고른다.
     * 그 전에는 늦게 도착한 요청이 조회 뒤에 회차를 만들 수 있다.
     */
    public List<Round> findCleanable(
            int keep, long graceMillis, long recollectWindowMillis, long createMarginMillis, int limit) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM round r WHERE phase = 'ENDED' AND session_cleaned_at IS NULL"
                        + " AND ((session_id IS NOT NULL"
                        + "   AND id NOT IN (SELECT id FROM (SELECT id FROM round WHERE phase = 'ENDED'"
                        + "     AND session_id IS NOT NULL ORDER BY id DESC LIMIT ?) latest)"
                        + "   AND (EXISTS (SELECT 1 FROM round_summary s WHERE s.round_id = r.id AND (s.recollect_at IS NULL"
                        + "       OR r.ended_at < TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))))"
                        + "     OR outcome = 'FAILED'"
                        + "     OR ended_at < TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))))"
                        + " OR (session_id IS NULL AND session_key IS NOT NULL"
                        + "   AND sale_open_at < TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))))"
                        + " ORDER BY id LIMIT ?",
                MAPPER,
                keep,
                -recollectWindowMillis * 1000,
                -graceMillis * 1000,
                -createMarginMillis * 1000,
                limit);
    }

    /**
     * 오래된 라운드 행을 지운다. 최근 {@code retain}개 라운드(진행 중 포함)보다 오래됐고, 끝났고, 회차를 이미 지웠거나 만든 적이 없는 것만 대상이다. 회차 정리와 결과 집계가 아직 읽을 행은 남는다. 최대
     * {@code limit}개를 지우고 지운 수를 돌려준다.
     */
    public int deleteOld(int retain, int limit) {
        List<Long> cutoff =
                jdbc.queryForList("SELECT id FROM round ORDER BY id DESC LIMIT 1 OFFSET ?", Long.class, retain);
        if (cutoff.isEmpty()) {
            return 0;
        }
        return jdbc.update(
                "DELETE FROM round WHERE id <= ? AND phase = 'ENDED'"
                        + " AND (session_cleaned_at IS NOT NULL OR (session_id IS NULL AND session_key IS NULL))"
                        + " ORDER BY id LIMIT ?",
                cutoff.get(0),
                limit);
    }

    public boolean markSessionCleaned(long id) {
        return jdbc.update(
                        "UPDATE round SET session_cleaned_at = CURRENT_TIMESTAMP(6) WHERE id = ? AND session_cleaned_at IS NULL",
                        id)
                == 1;
    }

    /** 봇 반응 분포는 메모리의 라운드 집계에만 있으므로 결과 단계로 넘어갈 때 행에 남긴다. */
    public void saveReaction(long id, ReactionProfile profile) {
        jdbc.update("UPDATE round SET reaction_profile = ? WHERE id = ?", profile.encode(), id);
    }

    /** 결제 중인 참가자가 남아 다시 모을 시각이 된 라운드. 오래 기다린 것부터. */
    public List<Round> findRecollectable(int limit) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM round JOIN (SELECT round_id, recollect_at FROM round_summary"
                        + " WHERE recollect_at <= CURRENT_TIMESTAMP(6)) due ON due.round_id = round.id"
                        + " ORDER BY due.recollect_at LIMIT ?",
                MAPPER,
                limit);
    }

    /** 끝난 지 {@code window}가 지났는가. 끝나지 않았으면 false. */
    public boolean endedBefore(long id, Duration window) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM round WHERE id = ? AND ended_at <= TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))",
                Integer.class,
                id,
                -window.toNanos() / 1000);
        return n != null && n > 0;
    }

    public void countCollectAttempt(long id, Duration retryAfter) {
        jdbc.update(
                "UPDATE round SET collect_attempts = collect_attempts + 1,"
                        + " collect_retry_at = TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                retryAfter.toNanos() / 1000,
                id);
    }

    private static Round map(ResultSet rs, int row) throws SQLException {
        long session = rs.getLong("session_id");
        boolean noSession = rs.wasNull();
        return new Round(
                rs.getLong("id"),
                Scale.valueOf(rs.getString("scale")),
                Phase.valueOf(rs.getString("phase")),
                rs.getObject("phase_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                rs.getObject("sale_open_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                noSession ? null : session,
                rs.getString("outcome"),
                rs.getObject("sold_out_at", LocalDateTime.class) == null
                        ? null
                        : rs.getObject("sold_out_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                ReactionProfile.decode(rs.getString("reaction_profile")),
                rs.getString("session_key"));
    }
}
