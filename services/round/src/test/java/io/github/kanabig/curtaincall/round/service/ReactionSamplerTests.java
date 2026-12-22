package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.round.config.RoundProperties.Bot;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.ReactionProfile;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReactionSamplerTests {

    private static final Bot BOT = new Bot(
            0.2,
            30,
            8,
            Duration.ofMillis(600),
            0.7,
            Duration.ofMillis(100),
            Duration.ofSeconds(4),
            0.15,
            Duration.ofSeconds(6),
            0.3,
            "tok_approve",
            16,
            Duration.ofMinutes(5));

    @Test
    @DisplayName("봇마다 다른 반응 간격이 뽑히고 상·하한 안에 든다")
    void spread() {
        Random random = new Random(7);
        long[] samples = new long[201];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = ReactionSampler.sample(BOT, random);
        }
        assertThat(Arrays.stream(samples).distinct().count()).isGreaterThan(50);
        assertThat(Arrays.stream(samples)).allMatch(v -> v >= 100 && v <= 4000);
        long median = Arrays.stream(samples).sorted().toArray()[100];
        assertThat(median).isBetween(400L, 900L);
    }

    @Test
    @DisplayName("뛰는 봇의 반응 간격 분포를 요약한다")
    void profile() {
        RoundRun run =
                new RoundRun(1, 1, Instant.now(), new ScaleProperties.Settings("SMALL@1", 4, 30, 200, null, null));
        long[] values = {100, 300, 900, 4000};
        System.arraycopy(values, 0, run.reactionMillis, 0, 4);
        run.botLimit = 3;
        ReactionProfile profile = run.reactionProfile();
        assertThat(profile.bots()).isEqualTo(3);
        assertThat(profile.min()).isEqualTo(100);
        assertThat(profile.median()).isEqualTo(300);
        assertThat(profile.max()).isEqualTo(900);
    }
}
