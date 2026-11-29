package io.github.kanabig.curtaincall.event.repository;

import io.github.kanabig.curtaincall.event.dto.KopisSyncStatusView.LastRun;
import io.github.kanabig.curtaincall.event.entity.SyncStatus;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 관리 화면용 동기화 이력 조회. */
@Repository
public class KopisStatusRepository {

    private final JdbcTemplate jdbc;

    public KopisStatusRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 가장 최근 실행. staleBefore보다 먼저 시작해 아직 RUNNING인 행은 중간에 죽은 실행이라 FAILED로 읽는다. */
    public Optional<LastRun> latestRun(Instant staleBefore) {
        return jdbc
                .query(
                        "SELECT id, status, started_at, calls, listed, details_fetched, error FROM kopis_sync_run"
                                + " ORDER BY id DESC LIMIT 1",
                        (rs, n) -> {
                            SyncStatus status = SyncStatus.valueOf(rs.getString("status"));
                            if (status == SyncStatus.RUNNING
                                    && rs.getTimestamp("started_at").toInstant().isBefore(staleBefore)) {
                                status = SyncStatus.FAILED;
                            }
                            return new LastRun(
                                    rs.getLong("id"),
                                    status,
                                    rs.getInt("calls"),
                                    rs.getInt("listed"),
                                    rs.getInt("details_fetched"),
                                    rs.getString("error"));
                        })
                .stream()
                .findFirst();
    }
}
