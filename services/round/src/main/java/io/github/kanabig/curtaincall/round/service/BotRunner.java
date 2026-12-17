package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * 봇 한 명. 오픈 시각에 대기열에 들어가 입장하면 최대 매수 안에서 무작위로 점유하고 결제한다. 일부는 결제하지 않고 점유를 놓고, 일부는 점유가 끝날 즈음에 결제를 시작한다. 점유를 놓았거나 결제에 실패하면 다시 좌석을 골라, 확정하거나 입장이 끝날 때까지 이어 간다. 반응 속도는 봇마다 생성될 때 정해진다. 충돌하면 다른 좌석으로 다시 시도한다. 일반 사용자와 같은
 * gateway API만 쓴다.
 */
class BotRunner implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(BotRunner.class);
    private static final Duration PAYMENT_WAIT = Duration.ofSeconds(60);
    private static final Duration CANCEL_WAIT = Duration.ofSeconds(15);
    /** 취소 시점을 취소표 구간의 앞쪽 이 비율 안에 둔다. 풀린 좌석을 잡을 시간이 구간에 남는다. */
    private static final double CANCEL_SPREAD = 0.6;

    private final int index;
    private final RoundRun run;
    private final GatewayClient gateway;
    private final BotAccounts accounts;
    private final RoundProperties properties;
    private final Clock clock;
    private final java.util.concurrent.Semaphore prepareSlots;
    /** 이 봇의 반응 간격. 생성될 때 한 번 뽑는다. */
    private final long reactionMillis;
    /** 점유 만료 즈음에 결제를 시작하는 봇인지. */
    private final boolean latePayer;
    /** 확정한 주문을 취소표 구간에 취소하는 봇인지. */
    private final boolean canceller;

    BotRunner(
            int index,
            RoundRun run,
            GatewayClient gateway,
            BotAccounts accounts,
            RoundProperties properties,
            Clock clock,
            java.util.concurrent.Semaphore prepareSlots) {
        this.index = index;
        this.run = run;
        this.gateway = gateway;
        this.accounts = accounts;
        this.properties = properties;
        this.clock = clock;
        this.prepareSlots = prepareSlots;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        this.reactionMillis = ReactionSampler.sample(properties.bot(), random);
        this.latePayer = random.nextDouble() < properties.bot().latePayRate();
        this.canceller = random.nextDouble() < properties.bot().cancelRate();
        run.reactionMillis[index - 1] = reactionMillis;
    }

    /** 봇을 멈춰야 할 때 던진다. */
    private static final class Stopped extends RuntimeException {
        Stopped() {
            super(null, null, false, false);
        }
    }

    @Override
    public void run() {
        try {
            String token = prepare();
            if (token == null) {
                run.unprepared.incrementAndGet();
                return;
            }
            waitUntilOpen();
            if (!awaitBotLimit() || index > run.botLimit) {
                // 참가한 사용자 수만큼 봇을 덜어 냈다
                return;
            }
            List<Long> confirmed;
            try {
                confirmed = play(token);
            } finally {
                // 대기 중이면 대기열에서 뺀다. 입장한 자리는 이 호출로 비지 않는다(확정하면 queue가 빼고, 아니면 회수나 만료까지 남는다)
                if (!run.stopped) {
                    gateway.leaveQueue(token, run.sessionId);
                }
            }
            if (confirmed != null && canceller) {
                cancelWhenReleased(token, confirmed);
            }
        } catch (Stopped e) {
            // 연습이 중지됐다
        } catch (RuntimeException e) {
            log.warn("봇 {} 오류: {}", index, e.toString());
        } finally {
            run.finished.incrementAndGet();
        }
    }

    private String prepare() {
        try {
            prepareSlots.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped();
        }
        try {
            return accounts.tokenFor(index);
        } finally {
            prepareSlots.release();
        }
    }

    private void waitUntilOpen() {
        long wait = Duration.between(clock.instant(), run.saleOpenAt).toMillis();
        long jitter = ThreadLocalRandom.current().nextLong(0, reactionMillis + 1);
        sleep(Math.max(0, wait) + jitter);
    }

    /** 엔진이 봇 수를 정할 때까지 잠깐 기다린다. 멈췄으면 false. */
    private boolean awaitBotLimit() {
        while (!run.botLimitFixed) {
            if (run.stopped) {
                return false;
            }
            sleep(20);
        }
        return true;
    }

    /**
     * 점유하고 결제한다. 점유를 놓았거나 결제에 실패하면 반응 간격을 두고 다시 고른다. 포기와 늦은 결제는 봇마다 한 번만 한다. 주문이 확정되면 그 좌석을, 더 살 수 없으면 null을
     * 돌려준다.
     */
    private List<Long> play(String token) {
        String entryToken = enterAndWait(token);
        if (entryToken == null) {
            return null;
        }
        boolean mayAbandon = true;
        boolean mayPayLate = latePayer;
        while (true) {
            Hold hold = holdSeats(token, entryToken);
            if (hold == null) {
                return null;
            }
            sleep(interval());
            if (mayAbandon
                    && ThreadLocalRandom.current().nextDouble()
                            < properties.bot().abandonRate()) {
                mayAbandon = false;
                gateway.releaseHold(token, hold.id());
                sleep(interval());
                continue;
            }
            if (mayPayLate && hold.expiresAt() != null) {
                mayPayLate = false;
                // 점유가 끝날 즈음에 결제를 시작한다. 승인 중에 점유가 만료되면 다른 봇이 좌석을 가져갈 수 있다
                Instant startAt = hold.expiresAt().minus(properties.bot().latePayRemaining());
                long wait = Duration.between(clock.instant(), startAt).toMillis();
                if (wait > 0) {
                    sleep(wait);
                }
                run.latePayments.incrementAndGet();
            }
            Payment payment = pay(token, entryToken, hold.id());
            if (!payment.retry()) {
                return payment.confirmed();
            }
            sleep(interval());
        }
    }

    /** 점유한 좌석. */
    private record Hold(String id, Instant expiresAt) {}

    /** 좌석을 고쳐 가며 점유한다. 시도 상한을 넘겼거나 더 살 수 없는 응답이면 null. */
    private Hold holdSeats(String token, String entryToken) {
        for (int attempt = 0; attempt < properties.bot().maxHoldAttempts(); attempt++) {
            Set<Long> unavailable = unavailableSeats(token);
            if (unavailable == null) {
                sleep(interval());
                continue;
            }
            List<Long> pick = pickSeats(unavailable);
            if (pick.isEmpty()) {
                // 후보 좌석이 없으면 입장한 채로 기다린다. 점유가 풀리거나 취소로 좌석이 나오면 잡는다
                // 시도 횟수는 쓰지 않고 엔진이 멈추거나 입장이 끝날 때까지 이어진다
                attempt--;
                sleep(interval());
                continue;
            }
            run.attempts.incrementAndGet();
            ApiResponse hold = gateway.hold(token, entryToken, run.sessionId, pick);
            run.throttled.addAndGet(hold.throttled());
            if (hold.status() == 201) {
                run.succeeded.incrementAndGet();
                if (run.soldOut()) {
                    run.heldAfterSoldOut.incrementAndGet();
                }
                return new Hold(hold.text("holdId"), parseInstant(hold.text("expiresAt")));
            }
            if (hold.status() == 409 && hold.is("SEAT_ALREADY_HELD")) {
                run.conflicts.incrementAndGet();
                sleep(interval());
                continue;
            }
            // 4매 한도, 입장 토큰 만료 같은 경우는 더 시도하지 않는다
            log.debug("봇 {} 점유 중단: {} {}", index, hold.status(), hold.code());
            return null;
        }
        return null;
    }

    private static Instant parseInstant(String text) {
        try {
            return text == null ? null : Instant.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** 결제 시도의 결과. {@code retry}면 좌석이 풀렸으니 다시 살 수 있다. 확정했거나 결과를 모르면 다시 사지 않는다. */
    private record Payment(List<Long> confirmed, boolean retry) {
        static final Payment FAILED = new Payment(null, true);
        static final Payment UNKNOWN = new Payment(null, false);
    }

    private Payment pay(String token, String entryToken, String holdId) {
        ApiResponse order = gateway.createOrder(token, entryToken, holdId);
        run.throttled.addAndGet(order.throttled());
        if (!order.ok()) {
            log.info("봇 {} 주문 생성 실패 {} {}", index, order.status(), order.code());
            // 점유가 TTL(5분)까지 남아 다른 봇을 막지 않게 푼다
            gateway.releaseHold(token, holdId);
            run.failed.incrementAndGet();
            return Payment.FAILED;
        }
        String orderId = order.text("orderId");
        ApiResponse payment = gateway.startPayment(
                token, entryToken, orderId, properties.bot().cardToken());
        run.throttled.addAndGet(payment.throttled());
        if (!payment.ok()) {
            log.info("봇 {} 결제 시작 실패 {} {}", index, payment.status(), payment.code());
            run.failed.incrementAndGet();
            if (payment.ioError() || payment.status() >= 500) {
                // 결제가 시작됐을 수 있다. 다시 사면 두 번 살 수 있다
                return Payment.UNKNOWN;
            }
            gateway.releaseHold(token, holdId);
            return Payment.FAILED;
        }
        Instant deadline = clock.instant().plus(PAYMENT_WAIT);
        while (clock.instant().isBefore(deadline)) {
            sleep(500);
            ApiResponse state = gateway.order(token, orderId);
            run.throttled.addAndGet(state.throttled());
            if (!state.ok()) {
                continue;
            }
            String status = state.text("status");
            if ("CONFIRMED".equals(status)) {
                run.confirmed.incrementAndGet();
                List<Long> sold = seatIds(state.body());
                run.recordConfirmed(sold);
                return new Payment(sold, false);
            }
            if ("FAILED".equals(status)
                    || "EXPIRED".equals(status)
                    || "REFUNDED".equals(status)
                    || "REFUND_FAILED".equals(status)) {
                if ("REFUNDED".equals(status)) {
                    run.refunded.incrementAndGet();
                }
                log.info("봇 {} 주문 실패 status={} failureCode={}", index, status, state.text("failureCode"));
                run.failed.incrementAndGet();
                return Payment.FAILED;
            }
        }
        // 뒤늦게 확정될 수 있다
        run.failed.incrementAndGet();
        return Payment.UNKNOWN;
    }

    /**
     * 취소표 구간이 되면 구간 안의 무작위 시점에 확정한 예매를 취소한다. 환불이 끝나(CANCELLED) 좌석이 풀리면 매진 대기자가 입장한다. 구간이 시작되지 않은 채 라운드가 끝나면 봇이 멈춰
     * 취소하지 않는다.
     */
    private void cancelWhenReleased(String token, List<Long> seatIds) {
        while (!run.released) {
            sleep(100);
        }
        long spread = (long) (run.settings.phases().release().toMillis() * CANCEL_SPREAD);
        sleep(ThreadLocalRandom.current().nextLong(0, spread + 1));
        String reservationId = findReservation(token, seatIds);
        if (reservationId == null) {
            log.info("봇 {} 취소할 예매를 찾지 못했다 seats={}", index, seatIds);
            run.cancelFailed.incrementAndGet();
            return;
        }
        // 좌석이 풀리면 다른 봇이 다시 확정할 수 있다. 초과 판매로 세지 않게 요청 전에 뺀다
        run.recordCancelRequested(seatIds);
        ApiResponse cancel = gateway.cancelReservation(token, reservationId);
        if (!cancel.ok()) {
            log.info("봇 {} 취소 거절 {} {}", index, cancel.status(), cancel.code());
            run.recordConfirmed(seatIds);
            run.cancelFailed.incrementAndGet();
            return;
        }
        Instant deadline = clock.instant().plus(CANCEL_WAIT);
        while (clock.instant().isBefore(deadline)) {
            ApiResponse state = gateway.reservation(token, reservationId);
            if (state.ok() && "CANCELLED".equals(state.text("status"))) {
                run.cancelled.incrementAndGet();
                return;
            }
            sleep(300);
        }
        log.info("봇 {} 취소가 끝나지 않았다 reservation={}", index, reservationId);
        run.cancelFailed.incrementAndGet();
    }

    /** 확정한 좌석에 맞는 예매 ID. 예매가 만들어지기까지 잠깐 걸릴 수 있어 몇 번 본다. */
    private String findReservation(String token, List<Long> seatIds) {
        Set<Long> wanted = new HashSet<>(seatIds);
        for (int attempt = 0; attempt < 5; attempt++) {
            ApiResponse list = gateway.confirmedReservations(token);
            if (list.ok()) {
                for (JsonNode item : list.body().path("items")) {
                    if (item.path("sessionId").asLong() == run.sessionId
                            && new HashSet<>(seatIds(item)).equals(wanted)) {
                        return item.path("reservationId").asString();
                    }
                }
            }
            sleep(500);
        }
        return null;
    }

    /** 대기열에 들어가 입장 토큰을 받는다. 매진이거나 입장하지 못하면 null. */
    private String enterAndWait(String token) {
        boolean counted = false;
        for (int reentry = 0; reentry < 3; reentry++) {
            ApiResponse enter = gateway.enterQueue(token, run.sessionId);
            run.throttled.addAndGet(enter.throttled());
            if (enter.status() == 409 && enter.is("SALE_NOT_OPENED")) {
                // 시계가 조금 어긋난 경우. 잠시 뒤 다시
                sleep(300);
                reentry--;
                continue;
            }
            if (!enter.ok()) {
                return null;
            }
            if (!counted) {
                run.entered.incrementAndGet();
                counted = true;
            }
            String entry = waitForAdmission(token, enter);
            if (entry != null) {
                run.admitted.incrementAndGet();
                if (run.soldOut()) {
                    run.admittedAfterSoldOut.incrementAndGet();
                }
                return entry;
            }
        }
        return null;
    }

    /** ADMITTED면 토큰, 만료면 null(다시 진입). 매진이면 순번을 지키며 계속 기다린다(취소로 좌석이 풀리면 입장한다). */
    private String waitForAdmission(String token, ApiResponse first) {
        ApiResponse status = first;
        while (true) {
            String state = status.text("status");
            if ("ADMITTED".equals(state)) {
                return status.text("entryToken");
            }
            if ("EXPIRED".equals(state)) {
                return null;
            }
            long pollAfter = status.body() == null
                    ? 1000
                    : status.body().path("pollAfterMs").asLong(1000);
            sleep(Math.max(200, pollAfter));
            status = gateway.queueStatus(token, run.sessionId);
            run.throttled.addAndGet(status.throttled());
            if (status.status() == 404 || status.status() == 403) {
                throw new Stopped();
            }
        }
    }

    /** 점유됐거나 팔린 좌석. 조회에 실패하면 null. */
    private Set<Long> unavailableSeats(String token) {
        ApiResponse status = gateway.seatStatus(token, run.sessionId);
        run.throttled.addAndGet(status.throttled());
        if (!status.ok()) {
            return null;
        }
        Set<Long> unavailable = new HashSet<>();
        status.body().path("held").forEach(id -> unavailable.add(id.asLong()));
        status.body().path("sold").forEach(id -> unavailable.add(id.asLong()));
        run.markSoldOutIfFull(status.body().path("sold").size(), clock.millis());
        return unavailable;
    }

    /** 앞쪽 구역일수록 무겁게 뽑는다. 연석이 아니어도 된다. */
    private List<Long> pickSeats(Set<Long> unavailable) {
        List<SeatInfo> candidates = new ArrayList<>();
        for (SeatInfo seat : run.seats) {
            if (!unavailable.contains(seat.seatId())) {
                candidates.add(seat);
            }
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int count =
                Math.min(candidates.size(), random.nextInt(1, properties.rules().maxTickets() + 1));
        List<Long> picked = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double total = 0;
            for (SeatInfo seat : candidates) {
                total += weight(seat);
            }
            double target = random.nextDouble() * total;
            for (int j = 0; j < candidates.size(); j++) {
                target -= weight(candidates.get(j));
                if (target <= 0 || j == candidates.size() - 1) {
                    picked.add(candidates.remove(j).seatId());
                    break;
                }
            }
        }
        return picked;
    }

    private static double weight(SeatInfo seat) {
        return 1.0 / (1 + seat.sectionRank());
    }

    private static List<Long> seatIds(JsonNode order) {
        List<Long> ids = new ArrayList<>();
        order.path("seatIds").forEach(id -> ids.add(id.asLong()));
        return ids;
    }

    private long interval() {
        return (long) (reactionMillis * ThreadLocalRandom.current().nextDouble(0.7, 1.3));
    }

    private void sleep(long millis) {
        if (run.stopped) {
            throw new Stopped();
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped();
        }
        if (run.stopped) {
            throw new Stopped();
        }
    }
}
