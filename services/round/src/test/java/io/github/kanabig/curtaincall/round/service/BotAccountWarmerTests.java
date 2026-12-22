package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties.Phases;
import io.github.kanabig.curtaincall.round.config.ScaleProperties.Settings;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BotAccountWarmerTests {

    private final BotAccounts accounts = mock(BotAccounts.class);
    private final RoundProperties properties = mock(RoundProperties.class);

    private static Settings settings(int bots) {
        return new Settings("K@1", bots, 30, 200, new Phases(null, null, null, null, null), Map.of());
    }

    private BotAccountWarmer warmer(int small, int medium, int large) {
        ScaleProperties scales = new ScaleProperties(settings(small), settings(medium), settings(large));
        return new BotAccountWarmer(accounts, properties, scales, 4);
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
        verify(accounts, times(51)).tokenFor(anyInt());
    }

    @Test
    @DisplayName("연달아 실패하면 나머지 계정을 요청하지 않고 멈춘다")
    void stopsAfterConsecutiveFailures() {
        when(accounts.tokenFor(anyInt())).thenReturn(null);

        warmer(5, 20, 1000).warm();

        // 슬롯 4개가 동시에 나간 요청까지 더해도 전체(1001)에 한참 못 미친다
        org.mockito.Mockito.verify(accounts, org.mockito.Mockito.atMost(30)).tokenFor(anyInt());
        verify(accounts, org.mockito.Mockito.atLeast(20)).tokenFor(any(Integer.class));
    }
}
