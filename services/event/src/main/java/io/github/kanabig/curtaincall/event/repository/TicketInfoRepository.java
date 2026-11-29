package io.github.kanabig.curtaincall.event.repository;

import io.github.kanabig.curtaincall.event.dto.TicketInfo;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TicketInfoRepository {

    private final JdbcTemplate jdbc;

    public TicketInfoRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SessionTitle> findSession(long sessionId) {
        return jdbc
                .query(
                        "SELECT p.name, p.mt13id, s.start_at FROM session s"
                                + " JOIN sale_performance sp ON sp.id = s.performance_id"
                                + " JOIN performance p ON p.mt20id = sp.mt20id WHERE s.id = ?",
                        (rs, i) -> new SessionTitle(
                                rs.getString("name"),
                                rs.getString("mt13id"),
                                rs.getTimestamp("start_at").toInstant()),
                        sessionId)
                .stream()
                .findFirst();
    }

    /** 무대 쪽 열부터, 열 안에서는 왼쪽부터. */
    public List<TicketInfo.Seat> findSeats(String mt13id, List<Long> seatIds) {
        if (seatIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(mt13id);
        args.addAll(seatIds);
        return jdbc.query(
                "SELECT seat_id, floor, section, row_label, seat_no FROM hall_seat WHERE mt13id = ? AND seat_id IN ("
                        + String.join(",", Collections.nCopies(seatIds.size(), "?"))
                        + ") ORDER BY y, x",
                (rs, i) -> new TicketInfo.Seat(
                        rs.getLong("seat_id"),
                        rs.getInt("floor"),
                        rs.getString("section"),
                        rs.getString("row_label"),
                        rs.getInt("seat_no")),
                args.toArray());
    }

    public record SessionTitle(String performanceName, String venueId, Instant startAt) {}
}
