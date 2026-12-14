package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ResultRecordsClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.repository.ResultRepository;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * [RND-7] 결과 단계의 라운드에서 서버 기록을 모아 요약과 사용자 결과로 저장한다. 호출 횟수만큼 같은 값을 다시 쓰므로 여러 번 불러도 되고, 실패하면 라운드 행의 시도 횟수를 올려 한도까지만 다시 한다.
 * 라운드 상태 전이와 무관하게 {@code round_summary} 유무가 집계 여부다. 그래서 재시작으로 봇 집계를 잃었어도 서버 기록만으로 모은다.
 */
@Service
public class ResultCollector {

    private static final Logger log = LoggerFactory.getLogger(ResultCollector.class);
    private static final int BATCH = 5;

    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final RoundRepository rounds;
    private final ResultRepository results;
    private final ResultRecordsClient records;

    public ResultCollector(
            RoundProperties properties,
            ScaleProperties scales,
            RoundRepository rounds,
            ResultRepository results,
            ResultRecordsClient records) {
        this.properties = properties;
        this.scales = scales;
        this.rounds = rounds;
        this.results = results;
        this.records = records;
    }

    /** 결과 단계에 들어가 대기 시간이 지났거나 이미 끝난 라운드 중 아직 모으지 못한 것을 모은다. */
    public void collectPending() {
        long resultMillis = scales.of(Scale.SMALL).phases().result().toMillis();
        long delayMillis = properties.result().collectDelay().toMillis();
        List<Round> pending = rounds.findUncollected(properties.result().maxAttempts(), BATCH);
        for (Round round : pending) {
            boolean settled = round.phase() != io.github.kanabig.curtaincall.round.domain.Phase.RESULT
                    || rounds.resultSettled(round.id(), resultMillis, delayMillis);
            if (settled) {
                collect(round);
            }
        }
    }

    /** 한 라운드를 모아 저장한다. 성공이면 true. */
    public boolean collect(Round round) {
        if (round.sessionId() == null) {
            return false;
        }
        try {
            ResultAggregator.Output out = ResultAggregator.aggregate(new ResultAggregator.Input(
                    round.id(),
                    round.sessionId(),
                    round.outcome(),
                    round.saleOpenAt(),
                    round.soldOutAt(),
                    round.reaction(),
                    results.botIds(),
                    records.reservationRecords(round.sessionId()),
                    records.queueEntries(round.sessionId())));
            results.save(out.summary(), out.users());
            int pruned = results.prune(properties.result().retain());
            log.info(
                    "라운드 결과 저장 round={} users={} bots={} confirmed={} pruned={}",
                    round.id(),
                    out.summary().userCount(),
                    out.summary().botCount(),
                    out.summary().confirmedCount(),
                    pruned);
            return true;
        } catch (RuntimeException e) {
            rounds.countCollectAttempt(round.id());
            log.warn("라운드 결과 집계 실패 round={} {}", round.id(), e.toString());
            return false;
        }
    }
}
