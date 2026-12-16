package io.github.kanabig.curtaincall.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/** V18: 이미 진행 중인 주문이 배포 직후 만료되거나 환불 재전송에서 빠지지 않는지 본다. */
class OrderMigrationTests {

    @Test
    @DisplayName("진행 중인 주문은 결제 시작 시각이 배포 시각이 되고, 환불 중인 주문·예매는 재전송 대상이 된다")
    void backfillsInFlightOrders() throws Exception {
        try (MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("mysql:8.4"))) {
            mysql.start();
            String url = mysql.getJdbcUrl() + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";
            flyway(url, mysql).target("17").load().migrate();
            try (Connection c = DriverManager.getConnection(url, mysql.getUsername(), mysql.getPassword());
                    Statement s = c.createStatement()) {
                for (String[] row : new String[][] {
                    {"paying", "PAYMENT_REQUESTED"},
                    {"refunding", "REFUNDING"},
                    {"cancelling", "CONFIRMED"},
                    {"confirmed", "CONFIRMED"}
                }) {
                    s.executeUpdate("INSERT INTO orders (order_id, hold_id, user_id, session_id, seat_ids, amount,"
                            + " status, hold_expires_at, created_at) VALUES ('" + row[0] + "', UUID(), 1, 1, '[1]',"
                            + " 1000, '" + row[1] + "', UTC_TIMESTAMP(6), '2026-01-01')");
                }
                s.executeUpdate("INSERT INTO reservation (reservation_id, order_id, user_id, session_id, seat_ids,"
                        + " amount, status) VALUES ('r1', 'cancelling', 1, 1, '[1]', 1000, 'CANCEL_REQUESTED')");

                flyway(url, mysql).load().migrate();

                assertThat(one(
                                s,
                                "SELECT ABS(TIMESTAMPDIFF(SECOND, payment_started_at, UTC_TIMESTAMP(6))) < 60"
                                        + " FROM orders WHERE order_id = 'paying'"))
                        .isEqualTo("1");
                assertThat(one(
                                s,
                                "SELECT COUNT(*) FROM orders WHERE order_id IN ('refunding', 'cancelling')"
                                        + " AND next_resend_at <= UTC_TIMESTAMP(6)"))
                        .isEqualTo("2");
                assertThat(one(
                                s,
                                "SELECT COUNT(*) FROM orders WHERE order_id = 'confirmed' AND next_resend_at IS NULL"))
                        .isEqualTo("1");
            }
        }
    }

    private static org.flywaydb.core.api.configuration.FluentConfiguration flyway(String url, MySQLContainer mysql) {
        return Flyway.configure().dataSource(url, mysql.getUsername(), mysql.getPassword());
    }

    private static String one(Statement s, String sql) throws Exception {
        try (ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
