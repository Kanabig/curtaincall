package io.github.kanabig.curtaincall.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import io.github.kanabig.curtaincall.payment.service.PaymentResultService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** PAY-5 처리할 수 없는 취소 명령의 거절 응답과, PAYMENT_TIMEOUT으로 저장한 취소 의사가 늦은 승인을 환불하는지. */
class PaymentTerminationTests extends PaymentIntegrationTest {

    @Autowired
    PaymentResultService results;

    @Test
    @DisplayName("결제가 없는 주문의 취소 명령은 PaymentCancelRejected(PAYMENT_NOT_FOUND)")
    void rejectsUnknownPayment() throws Exception {
        String orderId = newOrderId();

        deliver(cancel(orderId, "pay_none", "SEAT_LOST"));

        assertThat(publishedTypes(orderId)).containsExactly("PaymentCancelRejected");
        var payload = publishedPayload(orderId, "PaymentCancelRejected");
        assertThat(payload.get("reason").asText()).isEqualTo("PAYMENT_NOT_FOUND");
        assertThat(payload.get("orderId").asText()).isEqualTo(orderId);
        assertThat(payload.get("paymentId").asText()).isEqualTo("pay_none");
    }

    @Test
    @DisplayName("결제 ID가 다르면 PAYMENT_ID_MISMATCH, 승인 없이 끝난 결제면 NOT_APPROVED")
    void rejectsMismatchAndFailed() throws Exception {
        String orderId = newOrderId();
        deliver(approveCommand(orderId, "tok_decline"));
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(status(orderId)).isEqualTo("FAILED"));

        deliver(cancel(orderId, "pay_other", "USER_CANCEL"));
        deliver(cancel(orderId, paymentId(orderId), "USER_CANCEL"));

        assertThat(publishedTypes(orderId))
                .containsExactly("PaymentFailed", "PaymentCancelRejected", "PaymentCancelRejected");
        assertThat(jdbc.queryForList(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.reason')) FROM outbox"
                                + " WHERE message_key = ? AND event_type = 'PaymentCancelRejected' ORDER BY id",
                        String.class,
                        orderId))
                .containsExactly("PAYMENT_ID_MISMATCH", "NOT_APPROVED");
    }

    @Test
    @DisplayName("PAYMENT_TIMEOUT 취소는 결제가 없거나 실패했으면 아무것도 응답하지 않는다")
    void timeoutCancelNeverRejects() {
        String none = newOrderId();
        String failed = newOrderId();
        deliver(approveCommand(failed, "tok_decline"));
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(status(failed)).isEqualTo("FAILED"));

        deliver(cancel(none, null, "PAYMENT_TIMEOUT"));
        deliver(cancel(failed, null, "PAYMENT_TIMEOUT"));

        assertThat(publishedTypes(none)).isEmpty();
        assertThat(publishedTypes(failed)).containsExactly("PaymentFailed");
    }

    @Test
    @DisplayName("승인된 결제의 PAYMENT_TIMEOUT 취소는 바로 환불한다")
    void timeoutCancelRefundsApproved() {
        String orderId = newOrderId();
        deliver(approveCommand(orderId, "tok_approve"));
        awaitStatus(orderId, "APPROVED");

        deliver(cancel(orderId, null, "PAYMENT_TIMEOUT"));

        awaitStatus(orderId, "CANCELLED");
        assertThat(PG.cancelledTransactions()).isEqualTo(1);
    }

    @Test
    @DisplayName("승인 호출 중에 온 취소는 저장해 두고, 승인되면 PaymentApproved 대신 환불한다")
    void intentDuringApprovalCall() {
        String orderId = newOrderId();
        PG.delayMs = 300;
        deliver(approveCommand(orderId, "tok_approve"));

        deliver(cancel(orderId, null, "PAYMENT_TIMEOUT"));

        awaitStatus(orderId, "CANCELLED");
        assertThat(publishedTypes(orderId)).containsExactly("PaymentCancelled");
        assertThat(PG.cancelledTransactions()).isEqualTo(1);
    }

    @RepeatedTest(20)
    @DisplayName("승인 확정과 취소 명령이 동시에 와도 환불 하나로 수렴한다")
    void approvalAndCancelRace() {
        String orderId = newOrderId();
        String paymentId = insert(orderId, "REQUESTED");
        PG.seed(orderId, 120000);
        EventEnvelope cancel = cancel(orderId, null, "PAYMENT_TIMEOUT");

        CompletableFuture.allOf(
                        CompletableFuture.runAsync(
                                () -> results.approved(paymentId, "mpg_seed_" + orderId, Instant.now())),
                        CompletableFuture.runAsync(() -> deliver(cancel)))
                .join();

        awaitStatus(orderId, "CANCELLED");
        assertThat(PG.cancelledTransactions()).isEqualTo(1);
        assertThat(publishedTypes(orderId)).containsOnlyOnce("PaymentCancelled");
    }

    @Test
    @DisplayName("취소 의사가 있는 UNKNOWN은 조회 제한 시간을 넘겨도 계속 조회하고, PG가 복구돼 승인으로 밝혀지면 환불한다")
    void unknownWithIntentKeepsInquiring() {
        String orderId = newOrderId();
        PG.hang = true;
        PG.hangMs = 2000;
        PG.inquiryFail = true;
        deliver(approveCommand(orderId, "tok_approve"));
        awaitStatus(orderId, "UNKNOWN");
        deliver(cancel(orderId, null, "PAYMENT_TIMEOUT"));
        expireInquiry(orderId);
        int attempts = attempts(orderId);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(attempts(orderId)).isGreaterThan(attempts + 1));

        PG.seed(orderId, 120000);
        PG.inquiryFail = false;

        awaitStatus(orderId, "CANCELLED");
        assertThat(publishedTypes(orderId)).containsExactly("PaymentCancelled");
    }

    @Test
    @DisplayName("취소 의사가 있는 UNKNOWN은 망취소에 실패해도 다시 확인한다")
    void netCancelFailureWithIntentRetries() {
        String orderId = newOrderId();
        PG.hang = true;
        PG.hangMs = 2000;
        PG.cancelFail = true;
        deliver(approveCommand(orderId, "tok_approve"));
        awaitStatus(orderId, "UNKNOWN");
        deliver(cancel(orderId, null, "PAYMENT_TIMEOUT"));
        expireInquiry(orderId);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(PG.cancelRequests()).isGreaterThanOrEqualTo(2));

        PG.cancelFail = false;

        awaitStatus(orderId, "FAILED");
    }

    @Test
    @DisplayName("승인 호출이 끝나지 않은 REQUESTED는 스케줄러가 UNKNOWN으로 회수한 뒤에도 취소 의사가 남아 환불된다")
    void staleRequestKeepsIntent() {
        String orderId = newOrderId();
        insert(orderId, "REQUESTED");
        PG.seed(orderId, 120000);
        deliver(cancel(orderId, null, "PAYMENT_TIMEOUT"));
        assertThat(status(orderId)).isEqualTo("REQUESTED");

        jdbc.update(
                "UPDATE payment SET created_at = ? WHERE order_id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)),
                orderId);

        awaitStatus(orderId, "CANCELLED");
        assertThat(publishedTypes(orderId)).containsExactly("PaymentCancelled");
    }

    private String insert(String orderId, String status) {
        String paymentId = "pay_" + UUID.randomUUID().toString().replace("-", "");
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update(
                "INSERT INTO payment (payment_id, order_id, user_id, amount, card_token, status, created_at,"
                        + " updated_at) VALUES (?, ?, '7', 120000, 'tok_approve', ?, ?, ?)",
                paymentId,
                orderId,
                status,
                now,
                now);
        return paymentId;
    }

    private EventEnvelope cancel(String orderId, String paymentId, String reason) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("orderId", orderId);
        payload.put("paymentId", paymentId);
        payload.put("amount", 120000);
        payload.put("reason", reason);
        return new EventEnvelope(
                UUID.randomUUID().toString(),
                "CancelPayment",
                "2026-11-14T12:00:00.000+09:00",
                orderId,
                objectMapper.valueToTree(payload));
    }

    private void expireInquiry(String orderId) {
        jdbc.update(
                "UPDATE payment SET inquiry_started_at = ? WHERE order_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(1))),
                orderId);
    }

    private int attempts(String orderId) {
        return jdbc.queryForObject("SELECT inquiry_attempts FROM payment WHERE order_id = ?", Integer.class, orderId);
    }

    private String paymentId(String orderId) {
        return jdbc.queryForObject("SELECT payment_id FROM payment WHERE order_id = ?", String.class, orderId);
    }

    private void awaitStatus(String orderId, String status) {
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(status(orderId)).isEqualTo(status));
    }
}
