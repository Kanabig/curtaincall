package io.github.kanabig.curtaincall.event.repository;

import io.github.kanabig.curtaincall.event.dto.Category;
import io.github.kanabig.curtaincall.event.dto.KopisFacility;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.VenueInfo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * [EVT-5] 공연 조회. 판매 등록된 공연(sale_performance)만 대상이고 KOPIS 호출 없이 DB만 읽는다.
 */
@Repository
public class PerformanceQueryRepository {

    private static final String FROM = " FROM sale_performance sp JOIN performance p ON p.mt20id = sp.mt20id";

    private static final String CATEGORY_COLUMNS =
            Arrays.stream(Category.values()).map(c -> " p." + c.column()).collect(Collectors.joining(","));

    private final JdbcTemplate jdbc;

    public PerformanceQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static List<Category> categories(ResultSet rs) throws SQLException {
        List<Category> result = new ArrayList<>();
        for (Category c : Category.values()) {
            if (rs.getBoolean(c.column())) {
                result.add(c);
            }
        }
        return result;
    }

    private static Boolean bool(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return rs.wasNull() ? null : value;
    }

    public record Row(
            long id,
            String kopisId,
            String name,
            String genre,
            String area,
            String state,
            java.time.LocalDate startDate,
            java.time.LocalDate endDate,
            boolean openRun,
            String venueId,
            String facilityName,
            String poster,
            String runtime,
            String age,
            String priceGuidance,
            String dateGuidance,
            String relates,
            String cast,
            String producer,
            String introImages,
            List<Category> categories,
            VenueInfo venue) {}

    /** 시설 상세를 아직 받지 못했으면 null. */
    private static VenueInfo venue(ResultSet rs) throws SQLException {
        if (rs.getString("venue_id") == null) {
            return null;
        }
        return new VenueInfo(
                rs.getString("phone"),
                rs.getString("website"),
                bool(rs, "parking_lot"),
                new KopisFacility.Accessibility(
                        bool(rs, "barrier_elevator"),
                        bool(rs, "barrier_parking"),
                        bool(rs, "barrier_restroom"),
                        bool(rs, "barrier_ramp")),
                new KopisFacility.Amenities(
                        bool(rs, "cafe"),
                        bool(rs, "restaurant"),
                        bool(rs, "convenience_store"),
                        bool(rs, "playroom"),
                        bool(rs, "nursing_room")));
    }

    public Optional<Row> find(long id) {
        return jdbc
                .query(
                        "SELECT sp.id, p.mt20id, p.name, p.genre, p.area, p.state, p.start_date, p.end_date, p.open_run,"
                                + " p.mt13id, p.facility_name, p.poster, p.runtime, p.age, p.price_guidance,"
                                + " p.date_guidance, p.relates, p.cast_names, p.producer, p.intro_images,"
                                + CATEGORY_COLUMNS + ", v.mt10id AS venue_id, v.phone, v.website, v.parking_lot,"
                                + " v.barrier_elevator, v.barrier_parking, v.barrier_restroom, v.barrier_ramp, v.cafe,"
                                + " v.restaurant, v.convenience_store, v.playroom, v.nursing_room" + FROM
                                + " LEFT JOIN venue v ON v.mt10id = p.mt10id WHERE sp.id = ?",
                        (rs, i) -> new Row(
                                rs.getLong("id"),
                                rs.getString("mt20id"),
                                rs.getString("name"),
                                rs.getString("genre"),
                                rs.getString("area"),
                                rs.getString("state"),
                                rs.getDate("start_date").toLocalDate(),
                                rs.getDate("end_date").toLocalDate(),
                                rs.getBoolean("open_run"),
                                rs.getString("mt13id"),
                                rs.getString("facility_name"),
                                rs.getString("poster"),
                                rs.getString("runtime"),
                                rs.getString("age"),
                                rs.getString("price_guidance"),
                                rs.getString("date_guidance"),
                                rs.getString("relates"),
                                rs.getString("cast_names"),
                                rs.getString("producer"),
                                rs.getString("intro_images"),
                                categories(rs),
                                venue(rs)),
                        id)
                .stream()
                .findFirst();
    }
}
