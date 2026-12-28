package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.reservation.InventoryIntegrationTest;
import io.github.kanabig.curtaincall.reservation.entity.OwnHold;
import io.github.kanabig.curtaincall.reservation.entity.SeatHold;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RSV-1~4 좌석 점유. 동시성 테스트는 반복 실행해 전부 통과해야 하고, 교착과 락 대기 타임아웃은 InnoDB 지표로 센다. 점유 전략마다 하위 클래스가 같은 시나리오를 돌린다.
 */
abstract class AbstractSeatHoldTests extends InventoryIntegrationTest {

    static final int REPEAT = 30;
    static final long SESSION = 1L;

    @Autowired
    SeatHoldService service;

    @Autowired
    SeatInventoryService inventory;

    @Autowired
    TransactionTemplate tx;

    void seed(long sessionId, int seats) {
        jdbc.update(
                "INSERT INTO session_stock (session_id, status, seat_count, next_attempt_at) VALUES (?, 'READY', ?, NOW(6))",
                sessionId,
                seats);
        for (int id = 1; id <= seats; id++) {
            jdbc.update(
                    "INSERT INTO seat_inventory (session_id, seat_id, grade, price) VALUES (?, ?, 'R', 110000)",
                    sessionId,
                    id);
        }
    }

    /**
     * InnoDB 카운터(lock_deadlocks, lock_timeouts). INNODB_METRICS는 PROCESS 권한이 필요해 테스트 컨테이너의 root로 읽는다. 컨테이너는 테스트가 공유하지만 이 테스트가 도는
     * 동안 다른 동시성 테스트는 돌지 않으므로 전후 차이를 본다.
     */
    long innodbMetric(String name) throws Exception {
        String url;
        try (Connection app = jdbc.getDataSource().getConnection()) {
            url = app.getMetaData().getURL();
        }
        try (Connection root = DriverManager.getConnection(url, "root", "test");
                PreparedStatement ps =
                        root.prepareStatement("SELECT `COUNT` FROM information_schema.INNODB_METRICS WHERE NAME = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** 모든 작업을 한 번에 출발시키고 결과를 모은다. 예외도 결과로 돌려 보낸다. */
    <T> List<Object> runConcurrently(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch ready = new CountDownLatch(tasks.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        return task.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            ready.await();
            go.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    static boolean isSeatConflict(Object result) {
        return result instanceof BusinessException e && e.errorCode() == ReservationErrorCode.SEAT_ALREADY_HELD;
    }

    static boolean isLimit(Object result) {
        return result instanceof BusinessException e && e.errorCode() == ReservationErrorCode.PURCHASE_LIMIT_EXCEEDED;
    }

    @Test
    @DisplayName("점유하면 좌석이 HELD가 되고 TTL 5분의 만료 시각이 붙는다")
    void holdsSeats() {
        seed(SESSION, 10);

        SeatHold hold = service.hold(SESSION, 100L, List.of(3L, 1L));

        assertThat(hold.seatIds()).containsExactly(1L, 3L);
        assertThat(hold.expiresAt())
                .isBetween(
                        java.time.Instant.now().plusSeconds(290),
                        java.time.Instant.now().plusSeconds(301));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND status = 'HELD' AND hold_id = ? AND holder_id = 100",
                        Integer.class,
                        SESSION,
                        hold.holdId()))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("재고가 준비되지 않은 회차는 점유를 거절한다")
    void rejectsSessionThatIsNotReady() {
        jdbc.update("INSERT INTO session_stock (session_id, status, next_attempt_at) VALUES (9, 'PENDING', NOW(6))");

        assertThatThrownBy(() -> service.hold(9L, 100L, List.of(1L)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.SESSION_NOT_ON_SALE));
        assertThatThrownBy(() -> service.hold(404L, 100L, List.of(1L))).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("일부 좌석만 막혀도 전부 실패하고 나머지 좌석은 점유되지 않는다")
    void allOrNothing() {
        seed(SESSION, 10);
        service.hold(SESSION, 100L, List.of(2L));

        assertThatThrownBy(() -> service.hold(SESSION, 200L, List.of(1L, 2L, 3L)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.SEAT_ALREADY_HELD);
                    assertThat(e.properties()).containsEntry("seatIds", List.of(2L));
                });

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND holder_id = 200",
                        Integer.class,
                        SESSION))
                .isZero();
    }

    @Test
    @DisplayName("점유 시간이 지난 좌석은 정리 전에도 다른 사용자가 점유할 수 있다")
    void expiredHoldCanBeTakenBeforeCleanup() {
        seed(SESSION, 10);
        SeatHold first = service.hold(SESSION, 100L, List.of(1L, 2L));
        jdbc.update(
                "UPDATE seat_inventory SET expires_at = NOW(6) - INTERVAL 1 SECOND WHERE hold_id = ?", first.holdId());

        SeatHold second = service.hold(SESSION, 200L, List.of(2L, 3L));

        assertThat(second.seatIds()).containsExactly(2L, 3L);
        assertThat(jdbc.queryForObject(
                        "SELECT holder_id FROM seat_inventory WHERE session_id = ? AND seat_id = 2",
                        Long.class,
                        SESSION))
                .isEqualTo(200L);
        // 만료된 점유는 한도에도 세지 않는다: 100번 사용자는 다시 4매를 잡을 수 있다
        assertThat(service.hold(SESSION, 100L, List.of(4L, 5L, 6L, 7L)).seatIds())
                .hasSize(4);
    }

    @Test
    @DisplayName("점유를 풀면 좌석이 다시 비고, 남의 점유나 이미 푼 점유는 404다")
    void releaseHold() {
        seed(SESSION, 10);
        SeatHold hold = service.hold(SESSION, 100L, List.of(1L, 2L));

        assertThatThrownBy(() -> service.release(hold.holdId(), 999L)).isInstanceOf(BusinessException.class);
        service.release(hold.holdId(), 100L);

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND status = 'AVAILABLE'",
                        Integer.class,
                        SESSION))
                .isEqualTo(10);
        assertThatThrownBy(() -> service.release(hold.holdId(), 100L))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.HOLD_NOT_FOUND));
        assertThat(service.hold(SESSION, 200L, List.of(1L)).seatIds()).containsExactly(1L);
    }

    @Test
    @DisplayName("확정된 좌석은 한도에 합산되고 점유할 수 없다")
    void soldSeatsCountTowardLimit() {
        seed(SESSION, 10);
        jdbc.update(
                "UPDATE seat_inventory SET status = 'SOLD', hold_id = UUID(), holder_id = 100 WHERE session_id = ? AND seat_id IN (1, 2, 3)",
                SESSION);

        assertThatThrownBy(() -> service.hold(SESSION, 100L, List.of(4L, 5L)))
                .satisfies(e -> assertThat(isLimit(e)).isTrue());
        assertThat(service.hold(SESSION, 100L, List.of(4L)).seatIds()).containsExactly(4L);
        assertThatThrownBy(() -> service.hold(SESSION, 200L, List.of(1L)))
                .satisfies(e -> assertThat(isSeatConflict(e)).isTrue());
    }

    @Test
    @DisplayName("한 번에 4매를 넘기거나 중복·빈 요청은 거절한다")
    void validatesRequest() {
        seed(SESSION, 10);

        assertThatThrownBy(() -> service.hold(SESSION, 100L, List.of(1L, 2L, 3L, 4L, 5L)))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.hold(SESSION, 100L, List.of(1L, 1L))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.hold(SESSION, 100L, List.of())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.hold(SESSION, 100L, List.of(1L, 99L)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.properties()).containsEntry("seatIds", List.of(99L)));
    }

    @RepeatedTest(REPEAT)
    @DisplayName("같은 좌석을 50명이 동시에 점유하면 성공은 1건이다")
    void sameSeatManyUsersOneWinner() throws Exception {
        seed(SESSION, 10);
        long deadlocks = innodbMetric("lock_deadlocks");
        long timeouts = innodbMetric("lock_timeouts");

        List<Callable<SeatHold>> tasks = IntStream.rangeClosed(1, 50)
                .<Callable<SeatHold>>mapToObj(u -> () -> service.hold(SESSION, u, List.of(5L)))
                .toList();
        List<Object> results = runConcurrently(tasks);

        assertThat(results.stream().filter(r -> r instanceof SeatHold)).hasSize(1);
        assertThat(results.stream().filter(AbstractSeatHoldTests::isSeatConflict))
                .hasSize(49);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND status = 'HELD'",
                        Integer.class,
                        SESSION))
                .isEqualTo(1);
        assertThat(innodbMetric("lock_deadlocks") - deadlocks).isZero();
        assertThat(innodbMetric("lock_timeouts") - timeouts).isZero();
    }

    @RepeatedTest(REPEAT)
    @DisplayName("겹치는 좌석 집합을 서로 다른 순서로 요청해도 교착이 없고 좌석이 이중 점유되지 않는다")
    void overlappingSetsInDifferentOrders() throws Exception {
        seed(SESSION, 12);
        long deadlocks = innodbMetric("lock_deadlocks");
        long timeouts = innodbMetric("lock_timeouts");

        // 사용자마다 같은 좌석 풀(1~8)에서 서로 다른 순서로 4개를 고른다
        List<Callable<SeatHold>> tasks = new ArrayList<>();
        for (int u = 1; u <= 40; u++) {
            long user = u;
            List<Long> seats = new ArrayList<>(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L));
            Collections.shuffle(seats, new java.util.Random(u));
            List<Long> pick = seats.subList(0, 4);
            tasks.add(() -> service.hold(SESSION, user, pick));
        }
        List<Object> results = runConcurrently(tasks);

        // 성공한 점유끼리 좌석이 겹치지 않고, 실패는 SEAT_ALREADY_HELD뿐이다
        List<Long> held = new ArrayList<>();
        for (Object result : results) {
            if (result instanceof SeatHold hold) {
                held.addAll(hold.seatIds());
            } else {
                assertThat(isSeatConflict(result)).as("실패 원인: %s", result).isTrue();
            }
        }
        assertThat(held).doesNotHaveDuplicates();
        assertThat(held).hasSizeGreaterThanOrEqualTo(4);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND status = 'HELD'",
                        Integer.class,
                        SESSION))
                .isEqualTo(held.size());
        assertThat(innodbMetric("lock_deadlocks") - deadlocks).isZero();
        assertThat(innodbMetric("lock_timeouts") - timeouts).isZero();
    }

    @RepeatedTest(REPEAT)
    @DisplayName("같은 사용자가 탭 10개로 동시에 요청해도 보유 좌석은 4매를 넘지 않는다")
    void sameUserManyTabsLimit() throws Exception {
        seed(SESSION, 40);
        long deadlocks = innodbMetric("lock_deadlocks");
        long timeouts = innodbMetric("lock_timeouts");

        List<Callable<SeatHold>> tasks = new ArrayList<>();
        for (int tab = 0; tab < 10; tab++) {
            long first = tab * 3 + 1;
            tasks.add(() -> service.hold(SESSION, 77L, List.of(first, first + 1)));
        }
        List<Object> results = runConcurrently(tasks);

        assertThat(results.stream().filter(r -> r instanceof SeatHold)).hasSize(2);
        assertThat(results.stream().filter(r -> !(r instanceof SeatHold)).allMatch(AbstractSeatHoldTests::isLimit))
                .isTrue();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND holder_id = 77",
                        Integer.class,
                        SESSION))
                .isEqualTo(4);
        assertThat(innodbMetric("lock_deadlocks") - deadlocks).isZero();
        assertThat(innodbMetric("lock_timeouts") - timeouts).isZero();
    }

    /** 결제 승인 뒤 확정. 만료 시각은 보지 않고 hold_id가 아직 내 것인지만 본다. */
    int confirm(String holdId) {
        return jdbc.update(
                "UPDATE seat_inventory SET status = 'SOLD', version = version + 1 WHERE hold_id = ? AND status = 'HELD'",
                holdId);
    }

    @RepeatedTest(REPEAT)
    @DisplayName("만료된 점유의 확정과 다른 사용자의 재점유가 겹치면 한쪽만 이긴다")
    void confirmRacesWithReholdAfterExpiry() throws Exception {
        seed(SESSION, 10);
        SeatHold first = service.hold(SESSION, 100L, List.of(1L, 2L));
        jdbc.update(
                "UPDATE seat_inventory SET expires_at = NOW(6) - INTERVAL 1 SECOND WHERE hold_id = ?", first.holdId());
        long deadlocks = innodbMetric("lock_deadlocks");
        long timeouts = innodbMetric("lock_timeouts");

        List<Callable<Object>> tasks =
                List.of(() -> confirm(first.holdId()), () -> service.hold(SESSION, 200L, List.of(1L, 2L)));
        List<Object> results = runConcurrently(tasks);

        int confirmed = (Integer) results.get(0);
        boolean reheld = results.get(1) instanceof SeatHold;
        assertThat(reheld ^ (confirmed == 2))
                .as("확정 %d행, 재점유 %s", confirmed, results.get(1))
                .isTrue();
        if (reheld) {
            assertThat(confirmed).isZero();
            assertThat(jdbc.queryForObject(
                            "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND status = 'HELD' AND holder_id = 200",
                            Integer.class,
                            SESSION))
                    .isEqualTo(2);
        } else {
            assertThat(isSeatConflict(results.get(1))).isTrue();
            assertThat(jdbc.queryForObject(
                            "SELECT COUNT(*) FROM seat_inventory WHERE session_id = ? AND status = 'SOLD' AND holder_id = 100",
                            Integer.class,
                            SESSION))
                    .isEqualTo(2);
        }
        assertThat(innodbMetric("lock_deadlocks") - deadlocks).isZero();
        assertThat(innodbMetric("lock_timeouts") - timeouts).isZero();
    }

    @RepeatedTest(REPEAT)
    @DisplayName("한도 행이 아직 없는 사용자가 처음부터 동시에 요청해도 교착이 없다")
    void firstRequestsRaceOnMissingQuotaRow() throws Exception {
        seed(SESSION, 40);
        long deadlocks = innodbMetric("lock_deadlocks");
        long timeouts = innodbMetric("lock_timeouts");

        // 사용자 20명이 각각 탭 3개로 동시에 시작한다. 한도 행은 아무도 만들어 두지 않았다
        List<Callable<SeatHold>> tasks = new ArrayList<>();
        for (int user = 1; user <= 20; user++) {
            for (int tab = 0; tab < 3; tab++) {
                long u = user;
                long seat = (user + tab * 7L) % 40 + 1;
                tasks.add(() -> service.hold(SESSION, u, List.of(seat)));
            }
        }
        List<Object> results = runConcurrently(tasks);

        results.stream()
                .filter(r -> !(r instanceof SeatHold))
                .forEach(r -> assertThat(isSeatConflict(r)).as("실패 원인: %s", r).isTrue());
        assertThat(innodbMetric("lock_deadlocks") - deadlocks).isZero();
        assertThat(innodbMetric("lock_timeouts") - timeouts).isZero();
    }

    @RepeatedTest(REPEAT)
    @DisplayName("닫기와 점유가 겹쳐도 닫기가 커밋된 뒤에는 점유가 커밋되지 않고 교착도 없다")
    void noHoldCommitsAfterClose() throws Exception {
        seed(SESSION, 40);
        long deadlocks = innodbMetric("lock_deadlocks");
        long timeouts = innodbMetric("lock_timeouts");
        AtomicInteger heldAtClose = new AtomicInteger();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            long user = 100 + i;
            long seat = i + 1;
            tasks.add(() -> {
                // 첫 요청은 닫기와 겹치고, 두 번째 요청은 대체로 닫기 뒤에 온다
                Object first = service.hold(SESSION, user, List.of(seat));
                service.hold(SESSION, user, List.of(seat + 20));
                return first;
            });
        }
        tasks.add(() -> {
            Thread.sleep(ThreadLocalRandom.current().nextInt(15));
            tx.executeWithoutResult(status -> {
                inventory.close(SESSION, null, 1L);
                // 회차 행의 배타 락을 얻은 뒤의 첫 일반 읽기라, 닫기보다 먼저 커밋된 점유가 모두 보인다
                heldAtClose.set(held());
            });
            return "closed";
        });

        List<Object> results = runConcurrently(tasks);

        assertThat(results)
                .filteredOn(r -> r instanceof Exception)
                .allSatisfy(r -> assertThat(r)
                        .isInstanceOfSatisfying(
                                BusinessException.class,
                                e -> assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.SESSION_NOT_ON_SALE)));
        assertThat(held()).isEqualTo(heldAtClose.get());
        assertThat(innodbMetric("lock_deadlocks")).isEqualTo(deadlocks);
        assertThat(innodbMetric("lock_timeouts")).isEqualTo(timeouts);
    }

    private int held() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM seat_inventory WHERE status = 'HELD'", Integer.class);
    }

    @Test
    @DisplayName("[RSV-2] 같은 좌석을 다시 요청하면 기존 점유를 돌려주고, 일부만 겹치거나 남의 점유면 거절한다")
    void sameSeatsReturnExistingHold() {
        seed(SESSION, 20);
        SeatHold first = service.hold(SESSION, 100, List.of(1L, 2L, 3L, 4L));

        SeatHold again = service.hold(SESSION, 100, List.of(4L, 3L, 2L, 1L));

        assertThat(again.holdId()).isEqualTo(first.holdId());
        assertThat(again.seatIds()).isEqualTo(first.seatIds());
        assertConflict(100, List.of(1L, 2L));
        assertConflict(200, List.of(1L, 2L, 3L, 4L));
    }

    @Test
    @DisplayName("[RSV-2] 결제가 시작된 점유와 만료된 점유는 기존 것을 돌려주지 않는다")
    void payingOrExpiredHoldIsNotReturned() {
        seed(SESSION, 20);
        SeatHold paying = service.hold(SESSION, 100, List.of(1L));
        jdbc.update("UPDATE seat_inventory SET pay_locked = TRUE WHERE hold_id = ?", paying.holdId());
        assertConflict(100, List.of(1L));

        SeatHold expired = service.hold(SESSION, 100, List.of(2L));
        jdbc.update(
                "UPDATE seat_inventory SET expires_at = NOW(6) - INTERVAL 1 SECOND WHERE hold_id = ?",
                expired.holdId());
        assertThat(service.hold(SESSION, 100, List.of(2L)).holdId()).isNotEqualTo(expired.holdId());
    }

    @RepeatedTest(REPEAT)
    @DisplayName("[RSV-2] 같은 요청이 동시에 겹쳐도 모두 같은 점유를 받는다")
    void concurrentSameRequest() throws Exception {
        seed(SESSION, 20);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
            List<Callable<String>> calls = Collections.nCopies(4, () -> {
                start.await();
                return service.hold(SESSION, 100, List.of(1L, 2L)).holdId();
            });
            List<Future<String>> results = calls.stream().map(executor::submit).toList();
            start.countDown();

            List<String> holdIds = new ArrayList<>();
            for (Future<String> result : results) {
                holdIds.add(result.get());
            }
            assertThat(holdIds).containsOnly(holdIds.getFirst());
        }
    }

    @Test
    @DisplayName("[RSV-2] 내 점유 조회는 본인의 만료 전 점유와 결제 중 점유만 주문 ID와 함께 돌려준다")
    void ownHolds() {
        seed(1, 8);
        SeatHold ordered = service.hold(1, 100, List.of(2L, 1L));
        SeatHold plain = service.hold(1, 100, List.of(3L));
        SeatHold expired = service.hold(1, 100, List.of(4L));
        service.hold(1, 200, List.of(5L));
        jdbc.update(
                "INSERT INTO orders (order_id, hold_id, user_id, session_id, seat_ids, amount, status, hold_expires_at)"
                        + " VALUES ('ord_1', ?, 100, 1, '[1,2]', 1000, 'PENDING_PAYMENT', NOW(6))",
                ordered.holdId());
        jdbc.update(
                "UPDATE seat_inventory SET expires_at = NOW(6) - INTERVAL 1 SECOND WHERE hold_id = ?",
                expired.holdId());

        assertThat(service.myHolds(1, 100))
                .extracting(OwnHold::holdId, OwnHold::seatIds, OwnHold::orderId, OwnHold::paying)
                .containsExactly(
                        tuple(ordered.holdId(), List.of(1L, 2L), "ord_1", false),
                        tuple(plain.holdId(), List.of(3L), null, false));

        // 결제 중이면 만료 시각이 지나도 점유가 남는다
        jdbc.update(
                "UPDATE seat_inventory SET pay_locked = TRUE, expires_at = NOW(6) - INTERVAL 1 SECOND WHERE hold_id = ?",
                ordered.holdId());
        assertThat(service.myHolds(1, 100))
                .extracting(OwnHold::holdId, OwnHold::paying)
                .containsExactly(tuple(ordered.holdId(), true), tuple(plain.holdId(), false));

        jdbc.update("UPDATE seat_inventory SET status = 'SOLD' WHERE hold_id = ?", ordered.holdId());
        service.release(plain.holdId(), 100);
        assertThat(service.myHolds(1, 100)).isEmpty();
    }

    private void assertConflict(long userId, List<Long> seatIds) {
        assertThatThrownBy(() -> service.hold(SESSION, userId, seatIds))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.errorCode())
                                .isIn(
                                        ReservationErrorCode.SEAT_ALREADY_HELD,
                                        ReservationErrorCode.PURCHASE_LIMIT_EXCEEDED));
    }
}
