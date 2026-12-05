package io.github.kanabig.curtaincall.round.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** lobby_participant 테이블. 시각 판단은 round와 같이 DB 시각으로 한다. */
@Repository
public class LobbyRepository {

    private final JdbcTemplate jdbc;

    public LobbyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 참가 등록. 이미 있으면 확인 시각만 갱신한다. 사용자당 한 행이다. */
    public void join(long userId) {
        jdbc.update(
                "INSERT INTO lobby_participant (user_id) VALUES (?)"
                        + " ON DUPLICATE KEY UPDATE last_seen_at = CURRENT_TIMESTAMP(6)",
                userId);
    }

    /** 참가 확인. 참가한 적 있는 사용자만 갱신하고, 갱신했으면 true. */
    public boolean touch(long userId) {
        return jdbc.update("UPDATE lobby_participant SET last_seen_at = CURRENT_TIMESTAMP(6) WHERE user_id = ?", userId)
                == 1;
    }

    /** 마지막 확인이 {@code ttlMillis} 안인 참가자 수. */
    public int countActive(long ttlMillis) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM lobby_participant"
                        + " WHERE last_seen_at > TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))",
                Integer.class,
                -ttlMillis * 1000);
        return count == null ? 0 : count;
    }

    /** 오래 확인이 없는 기록을 지운다. */
    public int purge(long retentionMillis) {
        return jdbc.update(
                "DELETE FROM lobby_participant WHERE last_seen_at <= TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6))",
                -retentionMillis * 1000);
    }
}
