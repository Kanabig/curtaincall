package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.RoundProperties.Phases;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 라운드 하나의 봇을 띄우고 멈춘다. 계정 준비, 오픈 대기, 봇 실행, 매진 감시를 라운드 단위로 돌린다. */
@Service
public class BotSwarm {

    private static final Logger log = LoggerFactory.getLogger(BotSwarm.class);
    private static final long MONITOR_INTERVAL_MILLIS = 1000;
    private static final long SOLD_OUT_GRACE_MILLIS = 10_000;
    private static final int FINAL_CHECKS = 3;
    private static final long FINAL_CHECK_INTERVAL_MILLIS = 600;

    private final RoundProperties properties;
    private final GatewayClient gateway;
    private final BotAccounts accounts;
    private final ExecutorService executor;
    private final Clock clock;
    private final java.util.Set<RoundRun> running = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public BotSwarm(
            RoundProperties properties,
            GatewayClient gateway,
            BotAccounts accounts,
            ExecutorService botExecutor,
            Clock clock) {
        this.properties = properties;
        this.gateway = gateway;
        this.accounts = accounts;
        this.executor = botExecutor;
        this.clock = clock;
    }

    /** 봇을 띄운다. 봇은 계정을 준비한 뒤 오픈 시각까지 기다린다. */
    public void start(RoundRun run) {
        running.add(run);
        run.task = executor.submit(() -> execute(run));
        log.info("봇 시작 round={} session={} bots={} seats={}", run.roundId, run.sessionId, run.bots, run.seats.size());
    }

    /** 프로세스를 내릴 때 돌고 있는 봇을 모두 멈춘다. 안 하면 실행기가 닫히면서 봇이 끝나기를 기다린다. */
    @jakarta.annotation.PreDestroy
    void stopAll() {
        running.forEach(this::stop);
    }

    public void stop(RoundRun run) {
        run.stopped = true;
        if (run.task != null) {
            run.task.cancel(true);
        }
    }

    /** 계정 준비, 오픈 대기, 봇 실행, 매진 감시를 한 연습 단위로 돌린다. */
    private void execute(RoundRun run) {
        Semaphore prepareSlots = new Semaphore(properties.bot().prepareConcurrency());
        try (ExecutorService bots = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (int n = 1; n <= run.bots; n++) {
                bots.submit(new BotRunner(n, run, gateway, accounts, properties, clock, prepareSlots));
            }
            Thread monitor = Thread.ofVirtual().start(() -> monitor(run));
            // 라운드가 오픈·매진·취소표 단계를 지나 끝날 때까지만 뛴다
            Phases phases = properties.phases();
            Instant giveUp =
                    run.saleOpenAt.plus(phases.open()).plus(phases.soldOut()).plus(phases.release());
            while (run.finished.get() < run.bots && !run.stopped) {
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
            checkSoldOutAtEnd(run);
            run.done = true;
            running.remove(run);
            log.info("봇 종료 {}", run.summary());
            log.info("봇 429 대기 횟수 {} (준비 못 한 봇 {})", run.throttled.get(), run.unprepared.get());
        }
    }

    /**
     * 마지막 구매가 감시 주기 사이에 끝나도 매진을 놓치지 않게 종료 직전에 다시 본다. 좌석 현황은 짧게 캐시되므로(reservation 기본 500ms) 한 번 읽은 값이 마지막 확정 전 스냅샷일 수 있어
     * 캐시 시간보다 길게 띄워 몇 번 더 읽는다. 여기서 잡은 매진 시각은 종료 시점이라 실제보다 늦을 수 있다.
     */
    private void checkSoldOutAtEnd(RoundRun run) {
        try {
            String token = accounts.tokenFor(0);
            for (int i = 0; i < FINAL_CHECKS && token != null && run.soldOutAtMillis.get() < 0; i++) {
                ApiResponse last = gateway.seatStatus(token, run.sessionId);
                if (last.ok()) {
                    run.markSoldOutIfFull(last.body().path("sold").size(), clock.millis());
                }
                if (run.soldOutAtMillis.get() < 0 && i < FINAL_CHECKS - 1) {
                    Thread.sleep(FINAL_CHECK_INTERVAL_MILLIS);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("종료 전 좌석 현황 조회 실패 {}", e.toString());
        }
    }

    /** 오픈 뒤 좌석 현황을 1초마다 읽어 매진 시각을 잡는다. 사용자 구매분까지 센다. */
    private void monitor(RoundRun run) {
        String token = accounts.tokenFor(0);
        try {
            while (!run.done && !run.stopped) {
                Thread.sleep(MONITOR_INTERVAL_MILLIS);
                if (token == null || clock.instant().isBefore(run.saleOpenAt)) {
                    token = token == null ? accounts.tokenFor(0) : token;
                    continue;
                }
                ApiResponse status = gateway.seatStatus(token, run.sessionId);
                if (status.ok()) {
                    run.markSoldOutIfFull(status.body().path("sold").size(), clock.millis());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
