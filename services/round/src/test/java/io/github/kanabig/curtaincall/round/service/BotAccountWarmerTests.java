package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties.Phases;
import io.github.kanabig.curtaincall.round.config.ScaleProperties.Settings;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BotAccountWarmerTests {

    private final BotAccounts accounts = mock(BotAccounts.class);
    private final RoundProperties properties = mock(RoundProperties.class);
    private final MutableClock clock = new MutableClock();

    /** 시각을 직접 옮기는 시계. */
    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-23T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public java.time.ZoneId getZone() {
            return java.time.ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static Settings settings(int bots) {
        return new Settings("K@1", bots, 30, 200, new Phases(null, null, null, null, null), Map.of());
    }

    private BotAccountWarmer warmer(Clock clock, Duration maxWait, int concurrency, int small, int medium, int large) {
        RoundProperties.Bot bot =
                new RoundProperties.Bot(0.2, 30, 8, null, 0.7, null, null, 0.15, null, 0.3, "t", concurrency, maxWait);
        when(properties.bot()).thenReturn(bot);
        ScaleProperties scales = new ScaleProperties(settings(small), settings(medium), settings(large));
        BotAccountWarmer warmer = new BotAccountWarmer(accounts, properties, scales, clock);
        warmer.initialBackoffMillis = 5;
        warmer.maxBackoffMillis = 20;
        return warmer;
    }

    private BotAccountWarmer warmer(int small, int medium, int large) {
        return warmer(clock, Duration.ofMinutes(5), 4, small, medium, large);
    }

    private void blockForever() {
        when(accounts.tokenFor(anyInt())).thenAnswer(i -> {
            Thread.sleep(60_000);
            return "t";
        });
    }

    @Test
    @DisplayName("0번부터 가장 큰 봇 수까지 한 번씩 준비한다")
    void warmsEveryAccountOnce() {
        Set<Integer> seen = ConcurrentHashMap.newKeySet();
        when(accounts.tokenFor(anyInt())).thenAnswer(i -> {
            seen.add(i.getArgument(0));
            return "t";
        });

        warmer(5, 20, 50).warm();

        assertThat(seen).hasSize(51).contains(0, 50);
        // 0번은 첫 성공 확인으로 한 번 더 불린다
        verify(accounts, times(52)).tokenFor(anyInt());
    }

    @Test
    @DisplayName("user가 아직 뜨지 않아 처음엔 실패해도 선준비가 꺼지지 않고 뜨면 이어서 준비한다")
    void waitsForUserToComeUp() {
        AtomicInteger calls = new AtomicInteger();
        when(accounts.tokenFor(anyInt())).thenAnswer(i -> calls.incrementAndGet() <= 3 ? null : "t");
        BotAccountWarmer warmer = warmer(Clock.systemUTC(), Duration.ofSeconds(30), 4, 2, 2, 5);

        warmer.warm();

        // 첫 성공 전 3번 실패, 성공 1번, 이후 0~5번 6개
        assertThat(calls.get()).isEqualTo(3 + 1 + 6);
        assertThat(warmer.allows(5)).isTrue();
    }

    @Test
    @DisplayName("첫 성공 뒤 실패한 계정은 한도 안에서 다시 시도한다")
    void retriesFailedAccounts() {
        AtomicInteger third = new AtomicInteger();
        when(accounts.tokenFor(anyInt())).thenAnswer(i -> {
            int n = i.getArgument(0);
            return n == 3 && third.incrementAndGet() <= 2 ? null : "t";
        });

        warmer(Clock.systemUTC(), Duration.ofSeconds(30), 4, 2, 2, 5).warm();

        assertThat(third.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("계속 실패하면 한도 뒤에 포기하고 게이트가 열린다")
    void givesUpAndOpensGate() {
        when(accounts.tokenFor(anyInt())).thenReturn(null);
        BotAccountWarmer warmer = warmer(Clock.systemUTC(), Duration.ofMillis(300), 4, 2, 2, 1000);
        assertThat(warmer.allows(1000)).isFalse();

        warmer.warm();

        verify(accounts, atLeast(2)).tokenFor(0);
        assertThat(warmer.allows(1000)).isTrue();
    }

    @Test
    @DisplayName("선준비가 시작되기 전과 준비가 95% 미만인 동안은 대기실을 열지 않는다")
    void blocksUntilMostAreReady() {
        when(properties.enabled()).thenReturn(true);
        blockForever();
        BotAccountWarmer warmer = warmer(50, 800, 3000);
        assertThat(warmer.allows(50)).isFalse();

        warmer.start();
        when(accounts.preparedCount(3000)).thenReturn(2849);
        assertThat(warmer.allows(3000)).isFalse();
        warmer.stop();
    }

    @Test
    @DisplayName("준비가 95% 이상이면 열고, 작은 크기는 먼저 열린다")
    void opensAtNinetyFivePercent() {
        when(properties.enabled()).thenReturn(true);
        blockForever();
        BotAccountWarmer warmer = warmer(50, 800, 3000);
        warmer.start();
        when(accounts.preparedCount(50)).thenReturn(50);
        when(accounts.preparedCount(800)).thenReturn(760);
        when(accounts.preparedCount(3000)).thenReturn(2850);

        assertThat(warmer.allows(50)).isTrue();
        assertThat(warmer.allows(800)).isTrue();
        assertThat(warmer.allows(3000)).isTrue();
        warmer.stop();
    }

    @Test
    @DisplayName("상한 시간이 지나면 준비가 덜 돼도 연다")
    void opensAfterMaxWait() {
        when(properties.enabled()).thenReturn(true);
        blockForever();
        BotAccountWarmer warmer = warmer(50, 800, 3000);
        warmer.start();
        when(accounts.preparedCount(3000)).thenReturn(10);
        assertThat(warmer.allows(3000)).isFalse();

        clock.advance(Duration.ofMinutes(5).plusSeconds(1));

        assertThat(warmer.allows(3000)).isTrue();
        warmer.stop();
    }

    @Test
    @DisplayName("선준비를 쓰지 않으면 막지 않는다")
    void opensWhenDisabled() {
        when(properties.enabled()).thenReturn(false);
        BotAccountWarmer disabled = warmer(1, 1, 2);
        disabled.start();
        assertThat(disabled.allows(3000)).isTrue();
    }
}
