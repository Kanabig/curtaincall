package io.github.kanabig.curtaincall.event.repository;

import io.github.kanabig.curtaincall.event.dto.SeatSpec;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class HallSeatRepository {

    private final JdbcTemplate jdbc;

    public HallSeatRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 공연장 객석 수와 휠체어석 수. 공연장이 없으면 비어 있다. */
    public Optional<HallScale> findScale(String mt13id) {
        return jdbc
                .query(
                        "SELECT seat_scale, disabled_seat_scale FROM hall WHERE mt13id = ?",
                        (rs, i) -> new HallScale(
                                (Integer) rs.getObject("seat_scale"), (Integer) rs.getObject("disabled_seat_scale")),
                        mt13id)
                .stream()
                .findFirst();
    }

    /** 배치 머리 행을 넣는다. 이미 있으면 false. 같은 배치를 동시에 만들면 늦은 쪽은 앞선 트랜잭션이 끝날 때까지 기다렸다가 false를 받는다. */
    public boolean insertLayout(String layoutKey, int seatCount, Instant now) {
        return jdbc.update(
                        "INSERT IGNORE INTO hall_layout (layout_key, seat_count, generated_at) VALUES (?, ?, ?)",
                        layoutKey,
                        seatCount,
                        Timestamp.from(now))
                == 1;
    }

    public void insertSeats(String layoutKey, List<SeatRow> seats) {
        jdbc.batchUpdate(
                "INSERT INTO hall_seat (seat_id, layout_key, floor, section, row_label, seat_no, x, y, depth,"
                        + " wheelchair, grade) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                seats,
                1000,
                (ps, row) -> {
                    SeatSpec seat = row.spec();
                    ps.setLong(1, row.seatId());
                    ps.setString(2, layoutKey);
                    ps.setInt(3, seat.floor());
                    ps.setString(4, seat.section());
                    ps.setString(5, seat.row());
                    ps.setInt(6, seat.number());
                    ps.setInt(7, seat.x());
                    ps.setInt(8, seat.y());
                    ps.setInt(9, seat.depth());
                    ps.setBoolean(10, seat.wheelchair());
                    ps.setString(11, row.grade());
                });
    }

    /** 템플릿 좌석을 층·구역·등급으로 센다. 좌석 ID 순(무대 앞에서 뒤)이다. 템플릿이 아니면(없거나 등급 없는 공연장 배치) 비어 있다. */
    public List<SectionCount> countTemplateSections(String layoutKey) {
        return jdbc.query(
                "SELECT layout_key, floor, section, grade, COUNT(*) AS seats FROM hall_seat"
                        + " WHERE layout_key = ? AND grade IS NOT NULL GROUP BY layout_key, floor, section, grade"
                        + " ORDER BY MIN(seat_id)",
                (rs, i) -> new SectionCount(
                        rs.getString("layout_key"),
                        rs.getInt("floor"),
                        rs.getString("section"),
                        rs.getString("grade"),
                        rs.getInt("seats")),
                layoutKey);
    }

    public boolean hasLayout(String layoutKey) {
        Integer found =
                jdbc.queryForObject("SELECT COUNT(*) FROM hall_layout WHERE layout_key = ?", Integer.class, layoutKey);
        return found != null && found > 0;
    }

    /** 무대 쪽 열부터, 열 안에서는 왼쪽부터. */
    public List<SeatSpec> findSeats(String layoutKey) {
        return findSeatRows(layoutKey).stream().map(SeatRow::spec).toList();
    }

    /** 잠금 읽기라 트랜잭션 스냅샷이 아니라 최신 커밋을 본다. 동시에 만든 쪽이 방금 커밋한 배치를 읽을 때 쓴다. */
    public List<SeatSpec> findSeatsLatest(String layoutKey) {
        return findSeatRowsLatest(layoutKey).stream().map(SeatRow::spec).toList();
    }

    /** 좌석 ID를 포함한 배치. 정렬은 {@link #findSeats}와 같다. */
    public List<SeatRow> findSeatRows(String layoutKey) {
        return querySeats(layoutKey, "");
    }

    /** {@link #findSeatsLatest}의 좌석 ID 포함판. */
    public List<SeatRow> findSeatRowsLatest(String layoutKey) {
        return querySeats(layoutKey, " FOR SHARE");
    }

    private List<SeatRow> querySeats(String layoutKey, String lock) {
        return jdbc.query(
                "SELECT seat_id, floor, section, row_label, seat_no, x, y, depth, wheelchair, grade FROM hall_seat"
                        + " WHERE layout_key = ? ORDER BY y, x" + lock,
                (rs, i) -> new SeatRow(
                        rs.getLong("seat_id"),
                        new SeatSpec(
                                rs.getInt("floor"),
                                rs.getString("section"),
                                rs.getString("row_label"),
                                rs.getInt("seat_no"),
                                rs.getInt("x"),
                                rs.getInt("y"),
                                rs.getInt("depth"),
                                rs.getBoolean("wheelchair")),
                        rs.getString("grade")),
                layoutKey);
    }

    /** grade는 템플릿 좌석에만 있다. 공연장 배치는 null이다. */
    public record SeatRow(long seatId, SeatSpec spec, String grade) {}

    public record SectionCount(String layoutKey, int floor, String section, String grade, int seats) {}

    public record HallScale(Integer seatScale, Integer disabledSeatScale) {}
}
