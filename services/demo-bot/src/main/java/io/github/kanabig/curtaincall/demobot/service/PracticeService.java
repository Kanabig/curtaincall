package io.github.kanabig.curtaincall.demobot.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.demobot.client.ApiResponse;
import io.github.kanabig.curtaincall.demobot.client.GatewayClient;
import io.github.kanabig.curtaincall.demobot.config.DemoBotProperties;
import io.github.kanabig.curtaincall.demobot.dto.Applied;
import io.github.kanabig.curtaincall.demobot.dto.ConfigResponse;
import io.github.kanabig.curtaincall.demobot.dto.PracticeRequest;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStartResponse;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStatusResponse;
import io.github.kanabig.curtaincall.demobot.error.PracticeErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 연습 시작·조회·중지. 사용자당 연습은 하나이고 새로 시작하면 이전 것을 정리한다. 상태는 메모리에만 있어 demo-bot을 다시 띄우면 진행 중이던 연습은 조회되지 않는다(회차는 만료 시각에
 * event가 지운다).
 */
@Service
public class PracticeService {

    private static final Logger log = LoggerFactory.getLogger(PracticeService.class);
    private static final int MIN_COUNTDOWN_SECONDS = 5;
    private static final long MONITOR_INTERVAL_MILLIS = 1000;
    private static final long SOLD_OUT_GRACE_MILLIS = 10_000;

    private final DemoBotProperties properties;
    private final GatewayClient gateway;
    private final BotAccounts accounts;
    private final PracticeSessions sessions;
    private final ExecutorService executor;
    private final Clock clock;
    private final Map<Long, PracticeRun> runsByOwner = new ConcurrentHashMap<>();

    public PracticeService(
            DemoBotProperties properties,
            GatewayClient gateway,
            BotAccounts accounts,
            PracticeSessions sessions,
            ExecutorService botExecutor,
            Clock clock) {
        this.properties = properties;
        this.gateway = gateway;
        this.accounts = accounts;
        this.sessions = sessions;
        this.executor = botExecutor;
        this.clock = clock;
    }

    public ConfigResponse config() {
        DemoBotProperties.Defaults d = properties.defaults();
        return new ConfigResponse(
                properties.maxBots(),
                properties.maxSeats(),
                properties.maxCountdownSeconds(),
                properties.retentionMinutes(),
                new Applied(
                        clamp(d.bots(), 1, properties.maxBots()),
                        clamp(d.seats(), 1, properties.maxSeats()),
                        clamp(d.countdownSeconds(), MIN_COUNTDOWN_SECONDS, properties.maxCountdownSeconds()),
                        d.reaction()));
    }

    /** 요청 값을 상한 안으로 줄여 적용값을 정한다. 비어 있으면 기본값. */
    Applied apply(PracticeRequest request) {
        ConfigResponse config = config();
        Applied d = config.defaults();
        return new Applied(
                clamp(request.bots() == null ? d.bots() : request.bots(), 1, properties.maxBots()),
                clamp(request.seats() == null ? d.seats() : request.seats(), 1, properties.maxSeats()),
                clamp(
                        request.countdownSeconds() == null ? d.countdownSeconds() : request.countdownSeconds(),
                        MIN_COUNTDOWN_SECONDS,
                        properties.maxCountdownSeconds()),
                request.reaction() == null ? d.reaction() : request.reaction());
    }

    public synchronized PracticeStartResponse start(long userId, PracticeRequest request) {
        Applied applied = apply(request);
        long othersActive = runsByOwner.values().stream()
                .filter(run -> run.ownerUserId() != userId && run.active())
                .count();
        if (othersActive >= properties.maxConcurrentPractices()) {
            throw new BusinessException(PracticeErrorCode.PRACTICE_BUSY);
        }
        Instant saleOpenAt = clock.instant().plusSeconds(applied.countdownSeconds());
        // 실패하면(공연 미등록 등) 이전 연습은 그대로 둔다
        PracticeSessions.Created created =
                sessions.create(request.performanceId(), userId, applied.seats(), saleOpenAt);
        PracticeRun previous = runsByOwner.remove(userId);
        if (previous != null) {
            stop(previous);
        }
        List<SeatInfo> seats;
        try {
            seats = sessions.seats(created.sessionId());
        } catch (RuntimeException e) {
            sessions.delete(created.sessionId());
            throw e;
        }
        PracticeRun run = new PracticeRun(
                java.util.UUID.randomUUID().toString(),
                userId,
                created.sessionId(),
                saleOpenAt,
                created.expiresAt(),
                applied);
        run.seats = seats;
        runsByOwner.put(userId, run);
        run.task = executor.submit(() -> execute(run));
        log.info(
                "연습 시작 practice={} session={} bots={} seats={} countdown={}s reaction={}",
                run.practiceId(),
                run.sessionId(),
                applied.bots(),
                seats.size(),
                applied.countdownSeconds(),
                applied.reaction());
        return new PracticeStartResponse(run.practiceId(), run.sessionId(), saleOpenAt, applied);
    }

    /** 소유자의 연습. 아니면 404. 만료된 것은 한 번 EXPIRED로 보여 주고 그다음부터 404다. */
    public PracticeStatusResponse get(long userId, String practiceId) {
        PracticeRun run = owned(userId, practiceId);
        PracticeStatusResponse snapshot = run.snapshot(clock.instant());
        if (snapshot.status() == PracticeStatusResponse.Status.EXPIRED) {
            if (run.expiredServed) {
                runsByOwner.remove(userId, run);
                throw new BusinessException(PracticeErrorCode.PRACTICE_NOT_FOUND);
            }
            run.expiredServed = true;
            stop(run);
        }
        return snapshot;
    }

    public synchronized void delete(long userId, String practiceId) {
        PracticeRun run = owned(userId, practiceId);
        runsByOwner.remove(userId, run);
        stop(run);
        sessions.delete(run.sessionId());
    }

    /** 보존 시간이 지난 연습을 치운다. 조회가 없어도 메모리가 쌓이지 않게 주기적으로 부른다. */
    public void purgeExpired() {
        Instant cutoff = clock.instant().minus(Duration.ofMinutes(10));
        runsByOwner.values().removeIf(run -> {
            if (run.expiresAt.isBefore(cutoff)) {
                stop(run);
                return true;
            }
            return false;
        });
    }

    private PracticeRun owned(long userId, String practiceId) {
        PracticeRun run = runsByOwner.get(userId);
        if (run == null || !run.practiceId().equals(practiceId)) {
            throw new BusinessException(PracticeErrorCode.PRACTICE_NOT_FOUND);
        }
        return run;
    }

    private static void stop(PracticeRun run) {
        run.stopped = true;
        if (run.task != null) {
            run.task.cancel(true);
        }
    }

    /** 계정 준비, 오픈 대기, 봇 실행, 매진 감시를 한 연습 단위로 돌린다. */
    private void execute(PracticeRun run) {
        Semaphore prepareSlots = new Semaphore(properties.bot().prepareConcurrency());
        try (ExecutorService bots = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (int n = 1; n <= run.applied.bots(); n++) {
                bots.submit(new BotRunner(n, run, gateway, accounts, properties, clock, prepareSlots));
            }
            Thread monitor = Thread.ofVirtual().start(() -> monitor(run));
            Instant giveUp =
                    run.saleOpenAt.plus(Duration.ofMinutes(properties.bot().maxRunMinutes()));
            while (run.finished.get() < run.applied.bots() && !run.stopped) {
                long soldOutAt = run.soldOutAtMillis.get();
                // 매진 뒤에는 남은 봇이 할 일이 없다. 잠깐 두었다가 닫는다
                boolean soldOutLong = soldOutAt >= 0 && clock.millis() - soldOutAt > SOLD_OUT_GRACE_MILLIS;
                if (soldOutLong || clock.instant().isAfter(giveUp)) {
                    run.stopped = true;
                    bots.shutdownNow();
                    break;
                }
                Thread.sleep(500);
            }
            monitor.interrupt();
            bots.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            run.done = true;
            log.info("연습 종료 {}", run.snapshot(clock.instant()));
            log.info("연습 429 대기 횟수 {} (준비 못 한 봇 {})", run.throttled.get(), run.unprepared.get());
        }
    }

    /** 오픈 뒤 좌석 현황을 1초마다 읽어 매진 시각을 잡는다. 사용자 구매분까지 센다. */
    private void monitor(PracticeRun run) {
        String token = accounts.tokenFor(0);
        try {
            while (!run.done && !run.stopped) {
                Thread.sleep(MONITOR_INTERVAL_MILLIS);
                if (token == null || clock.instant().isBefore(run.saleOpenAt)) {
                    token = token == null ? accounts.tokenFor(0) : token;
                    continue;
                }
                ApiResponse status = gateway.seatStatus(token, run.sessionId);
                if (status.ok() && run.soldOutAtMillis.get() < 0) {
                    int sold = status.body().path("sold").size();
                    if (!run.seats.isEmpty() && sold >= run.seats.size()) {
                        run.soldOutAtMillis.set(clock.millis());
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
