package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 기동 직후 가장 큰 크기의 봇 수만큼 봇 계정과 토큰을 미리 준비한다. 새 스택의 첫 라운드는 대기실 시간(기본 30초) 안에 가입·로그인을 끝내지 못해 늦게 준비된 봇이 매진 뒤 진입을 거절당한다. 백그라운드에서
 * 돌아 라운드 순환을 막지 않고, 봇이 같은 계정을 먼저 준비 중이면 {@link BotAccounts}의 봇별 잠금이 중복 요청을 막는다. 이미 있는 계정은 로그인만 한다.
 *
 * <p>user가 아직 뜨지 않았을 수 있어, 첫 성공이 나올 때까지 백오프(2초에서 10초)로 기다린다. 첫 성공 뒤 실패한 계정은 모아서 다시 시도한다. 전체가 {@code maxWait}를 넘으면 포기한다. 이 동안(기동부터 선준비가 끝나거나 포기할 때까지) 봇 준비가
 * 95% 미만인 크기는 대기실을 열지 않는다({@link StartGate}). 끝나거나 포기하거나 상한이 지나면 열린다.
 */
@Component
public class BotAccountWarmer implements StartGate {

    private static final Logger log = LoggerFactory.getLogger(BotAccountWarmer.class);
    /** 대기실을 열려면 준비돼 있어야 하는 봇의 비율(%). */
    private static final int READY_PERCENT = 95;

    private final BotAccounts accounts;
    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final Clock clock;
    private final int concurrency;
    private final Duration maxWait;
    /** 첫 성공을 기다리거나 실패한 계정을 다시 시도할 때의 백오프. 테스트에서 줄인다. */
    long initialBackoffMillis = 2_000;

    long maxBackoffMillis = 10_000;
    private volatile boolean stopped;
    /** 선준비가 끝났거나 포기했거나 쓰지 않는다. 이후에는 대기실을 막지 않는다. */
    private volatile boolean done;

    private volatile Instant startedAt;
    private volatile Thread worker;

    public BotAccountWarmer(BotAccounts accounts, RoundProperties properties, ScaleProperties scales, Clock clock) {
        this.accounts = accounts;
        this.properties = properties;
        this.scales = scales;
        this.clock = clock;
        this.concurrency = properties.bot().warmupConcurrency();
        this.maxWait = properties.bot().warmupMaxWait();
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!properties.enabled() || concurrency <= 0) {
            done = true;
            return;
        }
        startedAt = clock.instant();
        worker = Thread.ofVirtual().name("bot-warmup").start(this::warm);
    }

    @jakarta.annotation.PreDestroy
    void stop() {
        stopped = true;
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
    }

    /**
     * 기동 직후에만 막는다. 이 크기의 봇 중 95% 이상이 준비됐거나, 선준비가 끝났거나 포기했거나, 시작한 지 {@code maxWait}가 지났으면 연다. 시작 전(기동 이벤트 전)에는 막는다.
     */
    @Override
    public boolean allows(int bots) {
        if (done) {
            return true;
        }
        Instant started = startedAt;
        if (started == null) {
            return false;
        }
        if (clock.instant().isAfter(started.plus(maxWait))) {
            return true;
        }
        return accounts.preparedCount(bots) * 100L >= bots * READY_PERCENT;
    }

    /** 첫 성공을 기다린 뒤 0번(감시용)부터 가장 큰 봇 수까지 준비하고, 실패한 계정을 한도 안에서 다시 시도한다. 끝나거나 포기하면 돌아온다. */
    void warm() {
        Instant begin = startedAt != null ? startedAt : clock.instant();
        Instant deadline = begin.plus(maxWait);
        long startedNanos = System.nanoTime();
        int max = Math.max(
                scales.small().bots(),
                Math.max(scales.medium().bots(), scales.large().bots()));
        int total = max + 1;
        List<Integer> failed = new ArrayList<>();
        try {
            if (!awaitFirstSuccess(deadline)) {
                log.warn("봇 계정 선준비를 포기한다: 첫 성공 없이 상한 시간이 지났다");
                return;
            }
            List<Integer> pending = new ArrayList<>();
            for (int n = 0; n <= max; n++) {
                pending.add(n);
            }
            long backoff = initialBackoffMillis;
            while (!pending.isEmpty() && !stopped) {
                failed = prepare(pending);
                if (failed.isEmpty()) {
                    break;
                }
                if (!clock.instant().plusMillis(backoff).isBefore(deadline)) {
                    log.warn("봇 계정 선준비를 포기한다: {}개가 상한 시간 안에 준비되지 않았다", failed.size());
                    break;
                }
                pending = failed;
                Thread.sleep(backoff);
                backoff = Math.min(backoff * 2, maxBackoffMillis);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // 끝났든 포기했든 대기실을 막지 않는다
            done = true;
            log.info(
                    "봇 계정 선준비 끝 total={} failed={} elapsedMs={}",
                    total,
                    failed.size(),
                    (System.nanoTime() - startedNanos) / 1_000_000);
        }
    }

    /** user가 뜰 때까지 0번 계정 하나로 확인한다. 성공하면 true, 상한이 지나거나 멈추면 false. */
    private boolean awaitFirstSuccess(Instant deadline) throws InterruptedException {
        long backoff = initialBackoffMillis;
        while (!stopped) {
            if (accounts.tokenFor(0) != null) {
                return true;
            }
            if (!clock.instant().plusMillis(backoff).isBefore(deadline)) {
                return false;
            }
            Thread.sleep(backoff);
            backoff = Math.min(backoff * 2, maxBackoffMillis);
        }
        return false;
    }

    /** 주어진 계정을 동시 수 안에서 준비하고, 준비하지 못한 번호를 돌려준다. */
    private List<Integer> prepare(List<Integer> ids) throws InterruptedException {
        ConcurrentLinkedQueue<Integer> failed = new ConcurrentLinkedQueue<>();
        AtomicInteger consecutive = new AtomicInteger();
        Semaphore slots = new Semaphore(concurrency);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int n : ids) {
                if (stopped) {
                    break;
                }
                slots.acquire();
                int bot = n;
                pool.submit(() -> {
                    try {
                        if (accounts.tokenFor(bot) != null) {
                            consecutive.set(0);
                        } else {
                            failed.add(bot);
                            consecutive.incrementAndGet();
                        }
                    } finally {
                        slots.release();
                    }
                });
                if (consecutive.get() >= concurrency * 2) {
                    // user가 중간에 멈춘 것으로 보고 이번 차례는 접고 백오프 뒤 다시 한다
                    for (int rest : ids.subList(ids.indexOf(n) + 1, ids.size())) {
                        failed.add(rest);
                    }
                    break;
                }
            }
        }
        return new ArrayList<>(failed);
    }
}
