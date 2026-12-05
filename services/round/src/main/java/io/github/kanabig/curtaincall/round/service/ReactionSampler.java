package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.RoundProperties.Bot;
import java.util.random.RandomGenerator;

/** 봇 반응 간격을 로그정규 분포에서 뽑는다. 중앙값과 폭은 설정값이고 결과는 [min, max]로 자른다. */
final class ReactionSampler {

    private ReactionSampler() {}

    static long sample(Bot bot, RandomGenerator random) {
        double median = bot.reactionMedian().toMillis();
        double value = median * Math.exp(bot.reactionSigma() * random.nextGaussian());
        long min = bot.reactionMin().toMillis();
        long max = bot.reactionMax().toMillis();
        return Math.max(min, Math.min(max, Math.round(value)));
    }
}
