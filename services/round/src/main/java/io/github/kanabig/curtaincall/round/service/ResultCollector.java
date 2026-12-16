package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ResultRecordsClient;
import io.github.kanabig.curtaincall.round.config.RoundConfig;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.repository.ResultRepository;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * [RND-7] 결과 단계의 라운드에서 서버 기록을 모아 요약과 사용자 결과로 저장한다. 호출 횟수만큼 같은 값을 다시 쓰므로 여러 번 불러도 되고, 실패하면 라운드 행에 다시 조회할 시각을 남기고 집계 기간({@link RoundRepository#COLLECT_WINDOW}) 안에서 계속 다시 한다. 내부 조회를 동기 호출하므로 tick이 아니라 전용 스케줄러에서 돈다.
 * 라운드 상태 전이와 무관하게 {@code round_summary} 유무가 집계 여부이고, 결제 중인 참가자가 있으면 {@code recollect_at}을 남겨 다시 모은다. 그래서 재시작으로 봇 집계를 잃었어도 서버 기록만으로 모은다.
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
        long delayMillis = properties.result().collectDelay().toMillis();
        List<Round> pending = rounds.findUncollected(BATCH);
        for (Round round : pending) {
            long resultMillis = scales.of(round.scale()).phases().result().toMillis();
            boolean settled = round.phase() != io.github.kanabig.curtaincall.round.domain.Phase.RESULT
                    || rounds.resultSettled(round.id(), resultMillis, delayMillis);
            if (settled) {
                collect(round);
            }
        }
    }

    /**
     * 결제 중인 참가자가 남은 라운드를 다시 모아 덮어쓴다. 모두 끝나거나 라운드가 끝난 지 {@code recollectWindow}가 지나면 멈춘다. 시도 횟수는 쓰지 않는다.
     */
    public void recollectDue() {
        for (Round round : rounds.findRecollectable(BATCH)) {
            recollect(round);
        }
    }

    @Scheduled(scheduler = RoundConfig.RESULT_SCHEDULER, fixedDelay = 1000)
    void scheduledCollect() {
        if (!properties.enabled()) {
            return;
        }
        try {
            collectPending();
        } catch (RuntimeException e) {
            log.warn("결과 집계 확인 실패", e);
        }
    }

    @Scheduled(scheduler = RoundConfig.RESULT_SCHEDULER, fixedDelay = 1000)
    void scheduledRecollect() {
        if (!properties.enabled()) {
            return;
        }
        try {
            recollectDue();
        } catch (RuntimeException e) {
            log.warn("결과 재집계 확인 실패", e);
        }
    }

    private void recollect(Round round) {
        try {
            ResultAggregator.Output out = aggregate(round);
            boolean recordsLost = results.findSummary(round.id())
                    .filter(s -> s.userCount() + s.botCount()
                            > out.summary().userCount() + out.summary().botCount())
                    .isPresent();
            if (recordsLost) {
                // 회차가 지워져 원본이 사라졌으면 저장된 결과가 더 낫다
                results.scheduleRecollect(round.id(), null);
                log.warn("원본 기록이 줄어 라운드 결과를 덮어쓰지 않는다 round={}", round.id());
                return;
            }
            save(round, out);
        } catch (RuntimeException e) {
            results.scheduleRecollect(round.id(), nextRecollect(round));
            log.warn("라운드 결과 재집계 실패 round={}", round.id(), e);
        }
    }

    /** 한 라운드를 모아 저장한다. 성공이면 true. */
    public boolean collect(Round round) {
        if (round.sessionId() == null) {
            return false;
        }
        try {
            ResultAggregator.Output out = aggregate(round);
            save(round, out);
            int pruned = results.prune(properties.result().retain());
            log.info(
                    "라운드 결과 저장 round={} users={} bots={} confirmed={} inProgress={} pruned={}",
                    round.id(),
                    out.summary().userCount(),
                    out.summary().botCount(),
                    out.summary().confirmedCount(),
                    out.summary().inProgressCount(),
                    pruned);
            return true;
        } catch (RuntimeException e) {
            rounds.countCollectAttempt(round.id(), properties.result().collectRetryInterval());
            log.warn("라운드 결과 집계 실패 round={} {}", round.id(), e.toString());
            return false;
        }
    }

    private ResultAggregator.Output aggregate(Round round) {
        return ResultAggregator.aggregate(new ResultAggregator.Input(
                round.id(),
                round.scale(),
                round.sessionId(),
                round.outcome(),
                round.saleOpenAt(),
                round.soldOutAt(),
                round.reaction(),
                results.botIds(),
                records.reservationRecords(round.sessionId()),
                records.queueEntries(round.sessionId())));
    }

    private void save(Round round, ResultAggregator.Output out) {
        results.save(out.summary(), out.users(), out.summary().inProgressCount() > 0 ? nextRecollect(round) : null);
    }

    /** 다음 재집계까지의 간격. 제한 시간이 지났으면 null. */
    private Duration nextRecollect(Round round) {
        return rounds.endedBefore(round.id(), properties.result().recollectWindow())
                ? null
                : properties.result().recollectInterval();
    }
}
