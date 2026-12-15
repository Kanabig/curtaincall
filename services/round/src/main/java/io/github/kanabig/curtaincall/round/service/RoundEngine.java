package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.repository.LobbyRepository;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * [RND-1~3] 라운드 순환 엔진. 대기실 → 오픈 → 매진 → 취소표 구간 → 결과를 고정 주기로 돌고 결과가 끝나면 다음 대기실을 연다.
 *
 * <p>상태는 round 행의 phase와 phase_ends_at에 있고 전이는 조건부 UPDATE다. 부수 효과(봇 시작·중지, 회차 닫기)는 전이에 성공한 쪽만 한다. 봇 집계는 메모리에만 있어서 재시작 뒤에는 이어 갈 수 없다. 오픈 전이면 봇을
 * 다시 띄워 이어 가고, 이미 열렸으면 결과 단계로 정리한다(outcome ABORTED). 결과 집계는 서버 기록만 쓰므로 재시작과 무관하게 결과 단계 라운드를 모은다.
 */
@Service
public class RoundEngine {

    private static final Logger log = LoggerFactory.getLogger(RoundEngine.class);
    static final String COMPLETED = "COMPLETED";
    static final String ABORTED = "ABORTED";
    static final String FAILED = "FAILED";
    private static final java.time.Duration COLLECT_INTERVAL = java.time.Duration.ofSeconds(1);

    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final LayoutCatalog layouts;
    private final RoundRepository rounds;
    private final RoundSessions sessions;
    private final LobbyService lobby;
    private final LobbyRepository participants;
    private final BotSwarm swarm;
    private final ResultCollector collector;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meters;
    private final ReentrantLock tickLock = new ReentrantLock();
    private final Map<Long, RoundRun> runs = new ConcurrentHashMap<>();
    private final Map<Scale, Instant> nextCreateAt = new ConcurrentHashMap<>();
    private final Map<Scale, Boolean> idle = new ConcurrentHashMap<>();
    private volatile Instant nextCollectAt = Instant.EPOCH;

    public RoundEngine(
            RoundProperties properties,
            ScaleProperties scales,
            LayoutCatalog layouts,
            RoundRepository rounds,
            RoundSessions sessions,
            LobbyService lobby,
            LobbyRepository participants,
            BotSwarm swarm,
            ResultCollector collector,
            Clock clock,
            ApplicationEventPublisher events,
            MeterRegistry meters) {
        this.properties = properties;
        this.scales = scales;
        this.layouts = layouts;
        this.rounds = rounds;
        this.sessions = sessions;
        this.lobby = lobby;
        this.participants = participants;
        this.swarm = swarm;
        this.collector = collector;
        this.clock = clock;
        this.events = events;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${round.tick-millis:500}")
    void scheduledTick() {
        try {
            tick();
        } catch (RuntimeException e) {
            log.warn("라운드 tick 실패 {}", e.toString());
        }
    }

    /** 한 번 진행한다. 몇 번을 불러도 전이는 한 번씩만 반영된다. */
    public void tick() {
        if (!properties.enabled()) {
            return;
        }
        collectResults();
        tickLock.lock();
        try {
            for (Scale scale : Scale.values()) {
                try {
                    tick(scale);
                } catch (RuntimeException e) {
                    // 한 크기의 실패가 다른 크기의 순환을 막지 않는다
                    log.warn("라운드 tick 실패 scale={} {}", scale, e.toString());
                }
            }
        } finally {
            tickLock.unlock();
        }
    }

    private void tick(Scale scale) {
        Optional<Round> active = rounds.findActive(scale);
        if (active.isEmpty()) {
            startNext(scale);
            return;
        }
        advance(active.get());
    }

    private ScaleProperties.Settings settings(Round round) {
        return scales.of(round.scale());
    }

    /** 결과 집계는 라운드 전이와 따로 돈다. 실패해도 순환을 막지 않는다. */
    private void collectResults() {
        if (clock.instant().isBefore(nextCollectAt)) {
            return;
        }
        nextCollectAt = clock.instant().plus(COLLECT_INTERVAL);
        try {
            collector.collectPending();
        } catch (RuntimeException e) {
            log.warn("결과 집계 확인 실패 {}", e.toString());
        }
    }

    private void advance(Round round) {
        ScaleProperties.Settings settings = settings(round);
        switch (round.phase()) {
            case WAITING -> tickWaiting(round);
            case OPEN -> tickOpen(round);
            case SOLD_OUT -> {
                if (rounds.isDue(round.id())
                        && move(
                                round,
                                Phase.SOLD_OUT,
                                Phase.RELEASE,
                                millis(settings.phases().release()))) {
                    RoundRun run = runs.get(round.id());
                    if (run != null) {
                        run.released = true;
                    }
                }
            }
            case RELEASE -> {
                if (rounds.isDue(round.id())) {
                    toResult(round, Phase.RELEASE, COMPLETED);
                }
            }
            case RESULT -> {
                if (rounds.isDue(round.id()) && rounds.end(round.id(), Phase.RESULT, COMPLETED)) {
                    count(Phase.RESULT, Phase.ENDED);
                    log.info("라운드 종료 round={}", round.id());
                    participants.purge(properties.lobby().retention().toMillis());
                    events.publishEvent(new RoundEnded(round.id()));
                }
            }
            case ENDED -> {}
        }
    }

    private void startNext(Scale scale) {
        ScaleProperties.Settings settings = scales.of(scale);
        if (clock.instant().isBefore(nextCreateAt.getOrDefault(scale, Instant.EPOCH))) {
            return;
        }
        if (lobby.participants(scale) == 0) {
            // 유휴. 참가자가 생기면 다음 tick에 대기실이 열린다
            if (!idle.getOrDefault(scale, false)) {
                idle.put(scale, true);
                log.info("참가자가 없어 순환을 멈춘다 scale={}", scale);
            }
            return;
        }
        if (idle.getOrDefault(scale, false)) {
            idle.put(scale, false);
            log.info("참가자가 들어와 순환을 다시 시작한다 scale={}", scale);
        }
        if (layouts.load(scale).isEmpty()) {
            return;
        }
        Optional<Round> created =
                rounds.createWaiting(scale, millis(settings.phases().waiting()));
        if (created.isEmpty()) {
            return;
        }
        count(null, Phase.WAITING);
        log.info(
                "라운드 대기실 열림 scale={} round={} saleOpenAt={}",
                scale,
                created.get().id(),
                created.get().saleOpenAt());
        tickWaiting(created.get());
    }

    private void tickWaiting(Round round) {
        ScaleProperties.Settings settings = settings(round);
        long id = round.id();
        if (round.sessionId() == null && !prepareSession(round)) {
            return;
        }
        Round current = rounds.find(id).orElse(round);
        if (current.phase() != Phase.WAITING) {
            return;
        }
        boolean due = rounds.isDue(id);
        RoundRun run = runs.get(id);
        if (run == null && !due) {
            // 대기실 중간에 재시작했다. 오픈이 충분히 남았으면 봇을 다시 띄운다
            if (rounds.opensAfter(id, minLeadMillis())) {
                startBots(current);
            } else {
                toResult(current, Phase.WAITING, ABORTED);
                return;
            }
            run = runs.get(id);
        }
        if (due) {
            if (run != null) {
                fixBotLimit(run, round.scale());
            }
            if (run == null) {
                toResult(current, Phase.WAITING, ABORTED);
            } else if (rounds.transitionToOpen(id, millis(settings.phases().open()))) {
                count(Phase.WAITING, Phase.OPEN);
                log.info("라운드 오픈 round={} session={}", id, current.sessionId());
            }
        }
    }

    /** 이 라운드의 봇 수가 정해졌으면 그 값. 대기실 동안과 이 프로세스가 모르는 라운드는 비어 있다. */
    public OptionalInt fixedBots(long roundId) {
        RoundRun run = runs.get(roundId);
        return run != null && run.botLimitFixed ? OptionalInt.of(run.botLimit) : OptionalInt.empty();
    }

    /**
     * 대기실이 끝날 때의 참가 사용자 수로 봇 수를 정한다. 봇 수 = max(0, 목표 경쟁자 수 - 참가자 수). 한 번 정하면 다시 바꾸지 않는다(tick이 반복돼도 전이 전 값이 그대로다).
     */
    private void fixBotLimit(RoundRun run, Scale scale) {
        if (!run.botLimitFixed) {
            int people = lobby.participants(scale);
            run.botLimit = Math.max(0, run.bots - people);
            run.botLimitFixed = true;
            log.info("봇 수 결정 round={} participants={} bots={}", run.roundId, people, run.botLimit);
        }
    }

    /** 대기실 시간 안에 회차를 만들고 붙인다. 만들지 못하면 라운드를 접고 잠시 뒤 다시 시도한다. */
    private boolean prepareSession(Round round) {
        long id = round.id();
        if (!rounds.opensAfter(id, minLeadMillis())) {
            failRound(round, null, "대기실 시간 안에 회차를 준비하지 못했다");
            return false;
        }
        long sessionId;
        try {
            String key = rounds.ensureSessionKey(id);
            sessionId = sessions.create(round.scale(), round.saleOpenAt(), key);
        } catch (RoundSessions.CreationUnknownException e) {
            // 다음 tick이 같은 키로 다시 요청한다. 대기실 시간이 다 되면 위에서 실패로 끝난다
            log.info("회차 생성 응답을 받지 못해 다시 요청한다 round={} {}", id, e.getMessage());
            return false;
        } catch (RuntimeException e) {
            failRound(round, null, "회차 생성 실패 " + e.getMessage());
            return false;
        }
        if (!rounds.attachSession(id, sessionId)) {
            // 같은 키의 요청은 같은 회차를 돌려받는다. 다른 쪽이 이미 붙인 회차는 닫지 않는다
            boolean attached = rounds.find(id)
                    .filter(r -> Long.valueOf(sessionId).equals(r.sessionId()))
                    .isPresent();
            if (!attached) {
                sessions.close(sessionId);
            }
            return false;
        }
        startBots(rounds.find(id).orElse(round));
        return true;
    }

    private void startBots(Round round) {
        Long sessionId = round.sessionId();
        if (sessionId == null || runs.containsKey(round.id())) {
            return;
        }
        List<SeatInfo> seats;
        try {
            seats = sessions.seats(sessionId);
        } catch (RuntimeException e) {
            failRound(round, sessionId, "좌석 배치 조회 실패 " + e.getMessage());
            return;
        }
        RoundRun run = new RoundRun(round.id(), sessionId, round.saleOpenAt(), settings(round));
        run.seats = seats;
        runs.put(round.id(), run);
        swarm.start(run);
    }

    private void failRound(Round round, Long sessionId, String reason) {
        log.warn("라운드 실패 round={} {}", round.id(), reason);
        if (rounds.end(round.id(), round.phase(), FAILED)) {
            count(round.phase(), Phase.ENDED);
            if (sessionId != null) {
                sessions.close(sessionId);
            }
            RoundRun run = runs.remove(round.id());
            if (run != null) {
                swarm.stop(run);
            }
            nextCreateAt.put(round.scale(), clock.instant().plus(properties.createRetryDelay()));
            events.publishEvent(new RoundEnded(round.id()));
        }
    }

    private void tickOpen(Round round) {
        ScaleProperties.Settings settings = settings(round);
        RoundRun run = runs.get(round.id());
        if (run == null) {
            // 재시작으로 봇 집계를 잃었다. 이미 열린 라운드는 이어 갈 수 없어 결과로 정리한다
            toResult(round, Phase.OPEN, ABORTED);
        } else if (run.soldOut()) {
            move(round, Phase.OPEN, Phase.SOLD_OUT, millis(settings.phases().soldOut()));
        } else if (rounds.isDue(round.id())) {
            toResult(round, Phase.OPEN, COMPLETED);
        }
    }

    private boolean move(Round round, Phase from, Phase to, long durationMillis) {
        if (rounds.transition(round.id(), from, to, durationMillis)) {
            count(from, to);
            log.info("라운드 {} → {} round={}", from, to, round.id());
            return true;
        }
        return false;
    }

    /** 결과 단계로 옮기고, 옮긴 쪽이 봇을 멈추고 회차를 닫는다. */
    private void toResult(Round round, Phase from, String outcome) {
        ScaleProperties.Settings settings = settings(round);
        RoundRun running = runs.get(round.id());
        if (running != null && running.reactionProfile() != null) {
            rounds.saveReaction(round.id(), running.reactionProfile());
        }
        if (!rounds.transitionWithOutcome(
                round.id(), from, Phase.RESULT, millis(settings.phases().result()), outcome)) {
            return;
        }
        count(from, Phase.RESULT);
        RoundRun run = runs.remove(round.id());
        if (run != null) {
            swarm.stop(run);
            log.info("라운드 결과 {}", run.summary());
        }
        if (round.sessionId() != null) {
            sessions.close(round.sessionId());
        }
        log.info("라운드 결과 단계 round={} outcome={}", round.id(), outcome);
    }

    private void count(Phase from, Phase to) {
        meters.counter("round.transitions", "from", from == null ? "NONE" : from.name(), "to", to.name())
                .increment();
    }

    /** 오픈 시각이 이만큼 남아 있어야 회차를 만들고 봇을 띄운다. 계정 준비와 대기열 입장 tick(1초)이 이 안에 들어가야 한다. */
    private long minLeadMillis() {
        return properties.minLead().toMillis();
    }

    private static long millis(java.time.Duration duration) {
        return duration.toMillis();
    }
}
