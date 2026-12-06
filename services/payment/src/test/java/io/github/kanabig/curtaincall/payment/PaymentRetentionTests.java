package io.github.kanabig.curtaincall.payment;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.payment.config.PaymentProperties;
import io.github.kanabig.curtaincall.payment.scheduler.PaymentRetentionScheduler;
import io.github.kanabig.curtaincall.payment.service.PaymentRetentionService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** [RND-8] 보존 기간이 지난 종결 결제만 지우고, 환불·거래 조회 대상은 나이와 상관없이 남긴다. */
class PaymentRetentionTests extends PaymentIntegrationTest {

    @Autowired
    PaymentRetentionService retention;

    @Autowired
    ApplicationContext context;

    @Autowired
    PaymentProperties properties;

    @Test
    @DisplayName("기본 설정에서는 정리를 켜지 않는다. 결제 행이 없으면 공연 전날까지 가능한 환불이 진행되지 않는다")
    void disabledByDefault() {
        assertThat(properties.retention().enabled()).isFalse();
        assertThat(context.getBeansOfType(PaymentRetentionScheduler.class)).isEmpty();
    }

    private void insert(String orderId, String status, Instant updatedAt) {
        jdbc.update(
                "INSERT INTO payment (payment_id, order_id, user_id, amount, card_token, status, created_at,"
                        + " updated_at) VALUES (?, ?, 'u', 10000, 'tok', ?, ?, ?)",
                "pay_" + orderId,
                orderId,
                status,
                Timestamp.from(updatedAt),
                Timestamp.from(updatedAt));
    }

    private List<String> remaining() {
        return jdbc.queryForList("SELECT order_id FROM payment ORDER BY order_id", String.class);
    }

    @Test
    @DisplayName("7일이 지난 APPROVED·FAILED·CANCELLED는 지우고, 최근 건과 처리 중인 상태는 남긴다")
    void purgesOnlyOldTerminalPayments() {
        Instant old = Instant.now().minus(8, ChronoUnit.DAYS);
        Instant recent = Instant.now().minus(1, ChronoUnit.DAYS);
        insert("a-old", "APPROVED", old);
        insert("b-old", "FAILED", old);
        insert("c-old", "CANCELLED", old);
        insert("d-recent", "APPROVED", recent);
        for (String status : List.of("REQUESTED", "UNKNOWN", "CANCELLING", "CANCEL_FAILED")) {
            insert("e-old-" + status, status, old);
        }

        assertThat(retention.purge()).isEqualTo(3);

        assertThat(remaining())
                .containsExactlyInAnyOrder(
                        "d-recent", "e-old-CANCELLING", "e-old-CANCEL_FAILED", "e-old-REQUESTED", "e-old-UNKNOWN");
        assertThat(retention.purge()).isZero();
    }
}
