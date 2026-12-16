package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.Hold;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.OrderRecord;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.QueueEntry;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.ReservationRecords;
import io.github.kanabig.curtaincall.round.client.ResultRecordsClient.Transition;
import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import io.github.kanabig.curtaincall.round.domain.ResultOutcome;
import io.github.kanabig.curtaincall.round.domain.RoundSummary;
import io.github.kanabig.curtaincall.round.domain.RoundSummary.TopEntry;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.domain.UserResult;
import io.github.kanabig.curtaincall.round.domain.UserResult.HistoryEntry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 서버 기록(reservation의 점유 집계·주문 이력, queue의 진입·입장 기록)을 참가자별 결과와 라운드 요약으로 바꾼다. 봇 쪽 관측값은 쓰지 않는다. 입출력만 있는 계산이라 외부 호출은 하지 않는다.
 */
final class ResultAggregator {

    private static final int TOP_SIZE = 10;
    private static final Set<String> PAYMENT_DONE = Set.of("CONFIRMED", "FAILED", "REFUNDING", "REFUND_FAILED");

    private ResultAggregator() {}

    record Input(
            long roundId,
            Scale scale,
            long sessionId,
            String outcome,
            Instant saleOpenAt,
            Instant soldOutAt,
            ReactionProfile reaction,
            Set<Long> botIds,
            ReservationRecords reservation,
            List<QueueEntry> entries) {}

    record Output(RoundSummary summary, List<UserResult> users) {}

    static Output aggregate(Input in) {
        Map<Long, QueueEntry> entries = new HashMap<>();
        in.entries().forEach(e -> entries.put(e.userId(), e));
        Map<Long, Hold> holds = new HashMap<>();
        in.reservation().holds().forEach(h -> holds.put(h.userId(), h));
        Map<Long, List<OrderRecord>> orders = new HashMap<>();
        in.reservation()
                .orders()
                .forEach(o -> orders.computeIfAbsent(o.userId(), k -> new ArrayList<>())
                        .add(o));

        Set<Long> ids = new TreeSet<>();
        ids.addAll(entries.keySet());
        ids.addAll(holds.keySet());
        ids.addAll(orders.keySet());
        Map<Long, Integer> numbers = number(ids, entries);

        List<UserResult> users = new ArrayList<>();
        List<TopEntry> confirmed = new ArrayList<>();
        Map<ResultOutcome, Integer> counts = new TreeMap<>();
        int bots = 0;
        for (long id : ids) {
            boolean bot = in.botIds().contains(id);
            List<OrderRecord> mine = orders.getOrDefault(id, List.of());
            ResultOutcome outcome = outcome(mine);
            counts.merge(outcome, 1, Integer::sum);
            if (bot) {
                bots++;
            }
            Instant confirmedAt = outcome == ResultOutcome.CONFIRMED ? confirmedAt(mine) : null;
            if (confirmedAt != null) {
                confirmed.add(new TopEntry(
                        numbers.get(id),
                        id,
                        bot,
                        Math.max(
                                0,
                                Duration.between(in.saleOpenAt(), confirmedAt).toMillis())));
            }
            if (!bot) {
                users.add(userResult(in.roundId(), id, numbers.get(id), outcome, entries.get(id), holds.get(id), mine));
            }
        }
        confirmed.sort(
                Comparator.comparingLong(TopEntry::confirmedAfterMillis).thenComparingInt(TopEntry::participantNo));
        List<TopEntry> top = List.copyOf(confirmed.subList(0, Math.min(TOP_SIZE, confirmed.size())));

        Long soldOutMillis = in.soldOutAt() == null
                ? null
                : Math.max(0, Duration.between(in.saleOpenAt(), in.soldOutAt()).toMillis());
        RoundSummary summary = new RoundSummary(
                in.roundId(),
                in.scale(),
                in.sessionId(),
                in.outcome(),
                in.saleOpenAt(),
                soldOutMillis,
                ids.size() - bots,
                bots,
                counts.getOrDefault(ResultOutcome.CONFIRMED, 0),
                counts.getOrDefault(ResultOutcome.REFUNDED, 0),
                counts.getOrDefault(ResultOutcome.CANCELLED, 0),
                counts.getOrDefault(ResultOutcome.MISSED, 0),
                counts.getOrDefault(ResultOutcome.IN_PROGRESS, 0),
                bots == 0 ? null : in.reaction(),
                top);
        return new Output(summary, users);
    }

    /** 진입이 빠른 순서(진입 기록이 없으면 뒤), 같으면 사용자 ID 순으로 1부터 번호를 붙인다. */
    private static Map<Long, Integer> number(Set<Long> ids, Map<Long, QueueEntry> entries) {
        List<Long> ordered = new ArrayList<>(ids);
        ordered.sort(Comparator.comparing(
                        (Long id) -> {
                            QueueEntry e = entries.get(id);
                            return e == null ? null : e.enteredAt();
                        },
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Comparator.naturalOrder()));
        Map<Long, Integer> numbers = new HashMap<>();
        for (int i = 0; i < ordered.size(); i++) {
            numbers.put(ordered.get(i), i + 1);
        }
        return numbers;
    }

    private static UserResult userResult(
            long roundId,
            long userId,
            int no,
            ResultOutcome outcome,
            QueueEntry entry,
            Hold hold,
            List<OrderRecord> orders) {
        List<HistoryEntry> history = new ArrayList<>();
        orders.forEach(o -> o.history().forEach(t -> history.add(new HistoryEntry(o.orderId(), t.status(), t.at()))));
        history.sort(Comparator.comparing(HistoryEntry::at, Comparator.nullsLast(Comparator.naturalOrder())));
        return new UserResult(
                roundId,
                userId,
                no,
                outcome,
                entry == null ? null : entry.initialPosition(),
                entry == null ? null : entry.enteredAt(),
                entry == null ? null : entry.admittedAt(),
                hold == null ? null : hold.firstAttemptAt(),
                hold == null ? null : hold.firstSuccessAt(),
                hold == null ? 0 : hold.attempts(),
                hold == null ? 0 : hold.conflicts(),
                paymentMillis(orders),
                List.copyOf(history));
    }

    /** 주문마다 마지막 상태를 보고 정한다. 확정이 하나라도 있으면 확정, 없으면 결제 중, 환불, 취소, 놓침 순이다. */
    private static ResultOutcome outcome(List<OrderRecord> orders) {
        boolean paying = false;
        boolean refunded = false;
        boolean cancelled = false;
        for (OrderRecord order : orders) {
            switch (lastStatus(order)) {
                case "CONFIRMED" -> {
                    return ResultOutcome.CONFIRMED;
                }
                case "PAYMENT_REQUESTED" -> paying = true;
                case "REFUNDING", "REFUNDED", "REFUND_FAILED" -> refunded = true;
                case "CANCEL_REQUESTED", "CANCELLED" -> cancelled = true;
                default -> {}
            }
        }
        if (paying) {
            return ResultOutcome.IN_PROGRESS;
        }
        if (refunded) {
            return ResultOutcome.REFUNDED;
        }
        return cancelled ? ResultOutcome.CANCELLED : ResultOutcome.MISSED;
    }

    private static String lastStatus(OrderRecord order) {
        return order.history().stream()
                .max(Comparator.comparing(Transition::at, Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(Transition::status)
                .orElse("");
    }

    /** 확정 주문이 둘 이상이면 가장 이른 확정 시각을 쓴다. */
    private static Instant confirmedAt(List<OrderRecord> orders) {
        return orders.stream()
                .filter(o -> "CONFIRMED".equals(lastStatus(o)))
                .flatMap(o -> o.history().stream())
                .filter(t -> "CONFIRMED".equals(t.status()) && t.at() != null)
                .map(Transition::at)
                .min(Comparator.naturalOrder())
                .orElse(null);
    }

    /** 처음 결제를 시작한 주문에서 결제 요청부터 확정·실패·환불 시작까지. 끝난 기록이 없으면 null. */
    private static Long paymentMillis(List<OrderRecord> orders) {
        Long best = null;
        Instant bestStart = null;
        for (OrderRecord order : orders) {
            Instant start = order.history().stream()
                    .filter(t -> "PAYMENT_REQUESTED".equals(t.status()) && t.at() != null)
                    .map(Transition::at)
                    .min(Comparator.naturalOrder())
                    .orElse(null);
            if (start == null || bestStart != null && !start.isBefore(bestStart)) {
                continue;
            }
            Instant end = order.history().stream()
                    .filter(t -> PAYMENT_DONE.contains(t.status()) && t.at() != null && !t.at().isBefore(start))
                    .map(Transition::at)
                    .min(Comparator.naturalOrder())
                    .orElse(null);
            bestStart = start;
            best = end == null ? null : Duration.between(start, end).toMillis();
        }
        return best;
    }
}
