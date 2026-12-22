package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 기동 직후 가장 큰 크기의 봇 수만큼 봇 계정과 토큰을 미리 준비한다. 새 스택의 첫 라운드는 대기실 시간(기본 30초) 안에 가입·로그인을 끝내지 못해 늦게 준비된 봇이 매진 뒤 진입을 거절당한다. 백그라운드에서
 * 돌아 라운드 순환을 막지 않고, 봇이 같은 계정을 먼저 준비 중이면 {@link BotAccounts}의 봇별 잠금이 중복 요청을 막는다. 이미 있는 계정은 로그인만 한다.
 */
@Component
public class BotAccountWarmer {

    private static final Logger log = LoggerFactory.getLogger(BotAccountWarmer.class);
    /** 연달아 이만큼 실패하면 gateway나 user가 내려간 것으로 보고 멈춘다. 라운드의 봇은 스스로 준비한다. */
    private static final int MAX_CONSECUTIVE_FAILURES = 20;

    private final BotAccounts accounts;
    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final int concurrency;
    private volatile boolean stopped;
    private volatile Thread worker;

    public BotAccountWarmer(
            BotAccounts accounts,
            RoundProperties properties,
            ScaleProperties scales,
            @Value("${round.bot.warmup-concurrency:16}") int concurrency) {
        this.accounts = accounts;
        this.properties = properties;
        this.scales = scales;
        this.concurrency = concurrency;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!properties.enabled() || concurrency <= 0) {
            return;
        }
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

    /** 0번(감시용)부터 가장 큰 봇 수까지 준비한다. 끝나거나 연달아 실패하면 돌아온다. */
    void warm() {
        int max = Math.max(
                scales.small().bots(),
                Math.max(scales.medium().bots(), scales.large().bots()));
        long startedAt = System.nanoTime();
        AtomicInteger ready = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicInteger consecutive = new AtomicInteger();
        Semaphore slots = new Semaphore(concurrency);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int n = 0; n <= max && !stopped; n++) {
                slots.acquire();
                if (consecutive.get() >= MAX_CONSECUTIVE_FAILURES) {
                    slots.release();
                    log.warn("봇 계정 선준비를 멈춘다: 연달아 {}번 실패", MAX_CONSECUTIVE_FAILURES);
                    break;
                }
                int bot = n;
                pool.submit(() -> {
                    try {
                        if (accounts.tokenFor(bot) != null) {
                            ready.incrementAndGet();
                            consecutive.set(0);
                        } else {
                            failed.incrementAndGet();
                            consecutive.incrementAndGet();
                        }
                    } finally {
                        slots.release();
                    }
                });
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.info(
                "봇 계정 선준비 끝 ready={} failed={} elapsedMs={}",
                ready.get(),
                failed.get(),
                (System.nanoTime() - startedAt) / 1_000_000);
    }
}
