package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.Hold;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.OrderRecord;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.QueueEntry;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.ReservationRecords;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.Transition;
import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import io.github.kanabig.curtaincall.round.domain.ResultOutcome;
import io.github.kanabig.curtaincall.round.domain.UserResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** [RND-7] 서버 기록을 결과로 바꾸는 계산. 봇 관측값 없이 기록만으로 같은 값이 나온다. */
class ResultAggregatorTests {

    private static final Instant OPEN = Instant.parse("2026-12-06T10:00:00Z");

    private static Instant at(long millis) {
        return OPEN.plusMillis(millis);
    }

    private static Transition t(String status, long millis) {
        return new Transition(status, at(millis));
    }

    private static ResultAggregator.Input input(
            Set<Long> bots, List<Hold> holds, List<OrderRecord> orders, List<QueueEntry> entries) {
        return new ResultAggregator.Input(
                7,
                io.github.kanabig.curtaincall.round.domain.Scale.SMALL,
                70,
                "COMPLETED",
                OPEN,
                at(4_000),
                new ReactionProfile(1, 100, 600, 900, 1_200),
                bots,
                new ReservationRecords(holds, orders),
                entries);
    }

    @Test
    @DisplayName("확정·환불·취소·놓침을 주문 마지막 상태로 가르고, 값이 기록과 같다")
    void outcomesAndValues() {
        // 1번 확정(결제 400ms), 2번 좌석을 놓쳐 환불, 3번 확정 뒤 취소, 4번 점유만 하고 주문 없음, 5번은 봇(확정)
        List<QueueEntry> entries = List.of(
                new QueueEntry(1, at(-500), 3L, at(100)),
                new QueueEntry(2, at(-400), 4L, at(200)),
                new QueueEntry(3, at(-300), 5L, at(300)),
                new QueueEntry(4, at(-200), 6L, at(400)),
                new QueueEntry(5, at(-600), 1L, at(50)));
        List<Hold> holds = List.of(
                new Hold(1, 5, 2, 3, at(150), at(700)),
                new Hold(2, 2, 1, 1, at(250), at(800)),
                new Hold(3, 1, 1, 0, at(350), at(900)),
                new Hold(4, 4, 0, 4, at(450), null),
                new Hold(5, 1, 1, 0, at(60), at(100)));
        List<OrderRecord> orders = List.of(
                new OrderRecord(
                        "o1",
                        1,
                        List.of(t("PENDING_PAYMENT", 710), t("PAYMENT_REQUESTED", 800), t("CONFIRMED", 1_200))),
                new OrderRecord(
                        "o2",
                        2,
                        List.of(
                                t("PENDING_PAYMENT", 810),
                                t("PAYMENT_REQUESTED", 900),
                                t("REFUNDING", 1_500),
                                t("REFUNDED", 1_700))),
                new OrderRecord(
                        "o3",
                        3,
                        List.of(
                                t("PENDING_PAYMENT", 910),
                                t("PAYMENT_REQUESTED", 1_000),
                                t("CONFIRMED", 1_100),
                                t("CANCEL_REQUESTED", 3_000),
                                t("CANCELLED", 3_100))),
                new OrderRecord(
                        "o5", 5, List.of(t("PENDING_PAYMENT", 110), t("PAYMENT_REQUESTED", 120), t("CONFIRMED", 160))));

        ResultAggregator.Output out = ResultAggregator.aggregate(input(Set.of(5L), holds, orders, entries));

        assertThat(out.users()).extracting(UserResult::userId).containsExactly(1L, 2L, 3L, 4L);
        UserResult one = out.users().get(0);
        assertThat(one.outcome()).isEqualTo(ResultOutcome.CONFIRMED);
        assertThat(one.queuePosition()).isEqualTo(3);
        assertThat(one.enteredAt()).isEqualTo(at(-500));
        assertThat(one.admittedAt()).isEqualTo(at(100));
        assertThat(one.firstHoldAt()).isEqualTo(at(700));
        assertThat(one.holdAttempts()).isEqualTo(5);
        assertThat(one.holdConflicts()).isEqualTo(3);
        assertThat(one.paymentMillis()).isEqualTo(400);
        assertThat(one.history())
                .extracting(h -> h.status())
                .containsExactly("PENDING_PAYMENT", "PAYMENT_REQUESTED", "CONFIRMED");
        assertThat(out.users().get(1).outcome()).isEqualTo(ResultOutcome.REFUNDED);
        assertThat(out.users().get(1).paymentMillis()).isEqualTo(600);
        assertThat(out.users().get(2).outcome()).isEqualTo(ResultOutcome.CANCELLED);
        UserResult four = out.users().get(3);
        assertThat(four.outcome()).isEqualTo(ResultOutcome.MISSED);
        assertThat(four.paymentMillis()).isNull();
        assertThat(four.history()).isEmpty();

        var summary = out.summary();
        assertThat(summary.userCount()).isEqualTo(4);
        assertThat(summary.botCount()).isEqualTo(1);
        assertThat(summary.confirmedCount()).isEqualTo(2);
        assertThat(summary.refundedCount()).isEqualTo(1);
        assertThat(summary.cancelledCount()).isEqualTo(1);
        assertThat(summary.missedCount()).isEqualTo(1);
        assertThat(summary.soldOutMillis()).isEqualTo(4_000);
        assertThat(summary.reaction()).isEqualTo(new ReactionProfile(1, 100, 600, 900, 1_200));
        // 참가자 번호는 진입이 빠른 순서(봇 5번이 가장 먼저 들어왔다)
        assertThat(out.users()).extracting(UserResult::participantNo).containsExactly(2, 3, 4, 5);
        // 먼저 확정한 순서: 봇(160ms), 사용자 1(1200ms). 취소한 3번은 확정으로 세지 않는다
        assertThat(summary.top()).extracting(top -> top.userId()).containsExactly(5L, 1L);
        assertThat(summary.top().get(0).bot()).isTrue();
        assertThat(summary.top().get(1).confirmedAfterMillis()).isEqualTo(1_200);
    }

    @Test
    @DisplayName("사용자가 없으면 요약만 나오고 사용자 결과는 비어 있다")
    void botsOnly() {
        List<OrderRecord> orders =
                List.of(new OrderRecord("o9", 9, List.of(t("PENDING_PAYMENT", 10), t("CONFIRMED", 90))));
        ResultAggregator.Output out = ResultAggregator.aggregate(
                input(Set.of(9L), List.of(new Hold(9, 1, 1, 0, at(5), at(8))), orders, List.of()));

        assertThat(out.users()).isEmpty();
        assertThat(out.summary().userCount()).isZero();
        assertThat(out.summary().botCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("기록이 하나도 없어도 요약이 나온다")
    void empty() {
        ResultAggregator.Output out = ResultAggregator.aggregate(input(Set.of(), List.of(), List.of(), List.of()));

        assertThat(out.users()).isEmpty();
        assertThat(out.summary().userCount()).isZero();
        assertThat(out.summary().botCount()).isZero();
        assertThat(out.summary().reaction()).isNull();
    }

    @Test
    @DisplayName("확정이 없고 결제 중인 주문이 있으면 IN_PROGRESS, 확정이 있으면 확정이다")
    void inProgress() {
        List<OrderRecord> orders = List.of(
                new OrderRecord("a", 1, List.of(t("PENDING_PAYMENT", 10), t("PAYMENT_REQUESTED", 20))),
                new OrderRecord("b", 2, List.of(t("PAYMENT_REQUESTED", 20), t("REFUNDED", 30))),
                new OrderRecord("c", 2, List.of(t("PAYMENT_REQUESTED", 40))),
                new OrderRecord("d", 3, List.of(t("PAYMENT_REQUESTED", 20), t("CONFIRMED", 30))),
                new OrderRecord("e", 3, List.of(t("PAYMENT_REQUESTED", 40))),
                new OrderRecord("f", 4, List.of(t("PENDING_PAYMENT", 40))));

        ResultAggregator.Output out = ResultAggregator.aggregate(input(Set.of(), List.of(), orders, List.of()));

        assertThat(out.users())
                .extracting(UserResult::outcome)
                .containsExactly(
                        ResultOutcome.IN_PROGRESS,
                        ResultOutcome.IN_PROGRESS,
                        ResultOutcome.CONFIRMED,
                        ResultOutcome.MISSED);
        assertThat(out.summary().inProgressCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("REFUND_FAILED는 환불과 같이 좌석을 잃은 것으로 세고 결제 시간도 닫는다")
    void refundFailed() {
        List<OrderRecord> orders =
                List.of(new OrderRecord("a", 1, List.of(t("PAYMENT_REQUESTED", 100), t("REFUND_FAILED", 400))));

        ResultAggregator.Output out = ResultAggregator.aggregate(input(Set.of(), List.of(), orders, List.of()));

        assertThat(out.users().get(0).outcome()).isEqualTo(ResultOutcome.REFUNDED);
        assertThat(out.users().get(0).paymentMillis()).isEqualTo(300);
    }

    @Test
    @DisplayName("취소가 거절돼 CONFIRMED로 돌아온 예매는 확정이다")
    void rejectedCancelStaysConfirmed() {
        List<OrderRecord> orders = List.of(new OrderRecord(
                "a",
                1,
                List.of(
                        t("PAYMENT_REQUESTED", 100),
                        t("CONFIRMED", 200),
                        t("CANCEL_REQUESTED", 300),
                        t("CONFIRMED", 400))));

        ResultAggregator.Output out = ResultAggregator.aggregate(input(Set.of(), List.of(), orders, List.of()));

        assertThat(out.users().get(0).outcome()).isEqualTo(ResultOutcome.CONFIRMED);
        assertThat(out.summary().cancelledCount()).isZero();
        assertThat(out.summary().top().get(0).confirmedAfterMillis()).isEqualTo(200);
    }
}
