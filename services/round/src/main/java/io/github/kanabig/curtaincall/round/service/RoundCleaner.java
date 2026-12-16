package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.CleanupProperties;
import io.github.kanabig.curtaincall.round.config.RoundConfig;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

/**
 * [RND-8] 끝난 라운드의 회차를 지운다. 회차 ID를 모르는 라운드(생성 응답 유실 등)는 생성 키로 찾는다. 회차 삭제는 event가 {@code SessionDeleted}로 알리고 reservation·queue가 재고·주문·대기열을 정리한다. 결과는 round_summary에 따로 있어
 * 정리 뒤에도 남는다.
 *
 * <p>실행 시점은 두 가지다. 라운드가 끝날 때 {@link RoundEnded}를 받아 바로 한 번 돌리고(주 경로), 주기 실행은 놓친 것을 거두는 안전망이다(재시작, 삭제 호출 실패, 집계 유예가 지나서야
 * 지울 수 있게 된 라운드). 시간 조건은 두지 않는다. 지우는 대상은 끝난 라운드 중 최근 {@code keep}개 밖의 오래된 회차라 진행 중인 라운드의 회차와 겹치지 않고, 라운드가 끝나는 순간 밀려나는 라운드가 생기므로 종료 시점 실행이 바로 일을 한다.
 * 회차를 지운 라운드 행도 결과 보존 개수({@code round.result.retain}) 밖으로 밀려나면 같이 지운다. 행을 남겨 두면 장시간 운영에서 라운드 수만큼 늘기만 한다. 삭제는 멱등이며(404도 성공), 실패하면 표시하지 않아 다시
 * 시도한다. 삭제는 gateway를 동기 호출하므로 {@link RoundConfig}의 전용 스레드 하나에서만 돌려 라운드 tick과 스레드를 나누지 않는다.
 */
@Service
public class RoundCleaner {

    private static final Logger log = LoggerFactory.getLogger(RoundCleaner.class);
    private static final int ROW_CHUNK = 1000;
    /** 오픈 직전에 받은 생성 요청이 event에서 커밋될 때까지의 여유. GatewayClient의 요청 제한 시간과 같다. */
    private static final Duration CREATE_MARGIN = Duration.ofSeconds(10);

    private static final Duration RECOLLECT_MARGIN = Duration.ofMinutes(1);

    private final RoundProperties properties;
    private final CleanupProperties cleanup;
    private final RoundRepository rounds;
    private final RoundSessions sessions;
    private final ThreadPoolTaskScheduler executor;
    private final AtomicBoolean requested = new AtomicBoolean();

    public RoundCleaner(
            RoundProperties properties,
            CleanupProperties cleanup,
            RoundRepository rounds,
            RoundSessions sessions,
            @Qualifier(RoundConfig.CLEANUP_SCHEDULER) ThreadPoolTaskScheduler executor) {
        if (cleanup.collectGrace().compareTo(RoundRepository.COLLECT_WINDOW) < 0) {
            // 집계 기간 안에 회차를 지우면 아직 모으지 못한 결과의 원본이 사라진다
            throw new IllegalArgumentException(
                    "round.cleanup.collect-grace는 결과 집계 기간(%s) 이상이어야 한다".formatted(RoundRepository.COLLECT_WINDOW));
        }
        if (cleanup.keep() < 1) {
            // 방금 끝난 라운드의 회차는 결과 화면이 닫히기 전까지 남긴다
            throw new IllegalArgumentException("round.cleanup.keep은 1 이상이어야 한다");
        }
        if (properties.result().retain() < cleanup.keep()) {
            // 라운드 행을 먼저 지우면 아직 남긴 회차를 정리 대상으로 찾을 수 없다
            throw new IllegalArgumentException("round.result.retain은 round.cleanup.keep 이상이어야 한다");
        }
        if (properties.result().recollectWindow().compareTo(RoundRepository.COLLECT_WINDOW) > 0) {
            throw new IllegalArgumentException(
                    "round.result.recollect-window는 결과 집계 기간(%s) 이하여야 한다".formatted(RoundRepository.COLLECT_WINDOW));
        }
        this.properties = properties;
        this.cleanup = cleanup;
        this.rounds = rounds;
        this.sessions = sessions;
        this.executor = executor;
    }

    /** 라운드가 끝났다. 정리 스레드에 한 번 맡기고 바로 돌아온다(tick을 막지 않는다). 이미 대기 중인 요청이 있으면 합친다. */
    @EventListener
    void onRoundEnded(RoundEnded event) {
        if (requested.compareAndSet(false, true)) {
            executor.execute(() -> {
                requested.set(false);
                scheduled();
            });
        }
    }

    /** 안전망. 전용 스레드 하나라 종료 시점 실행과 겹치지 않는다. */
    @Scheduled(scheduler = RoundConfig.CLEANUP_SCHEDULER, fixedDelayString = "${round.cleanup.interval:30s}")
    void scheduled() {
        try {
            cleanOnce();
        } catch (RuntimeException e) {
            log.warn("라운드 회차 정리 실패 {}", e.toString());
        }
    }

    /** 이번에 회차를 지운 라운드 수. 오래된 라운드 행도 함께 지운다. */
    public int cleanOnce() {
        if (!properties.enabled() || !cleanup.enabled()) {
            return 0;
        }
        List<Round> targets = rounds.findCleanable(
                cleanup.keep(),
                properties.result().maxAttempts(),
                cleanup.collectGrace().toMillis(),
                // 마지막 재집계가 원본을 읽을 여유를 둔다
                properties.result().recollectWindow().plus(RECOLLECT_MARGIN).toMillis(),
                CREATE_MARGIN.toMillis(),
                cleanup.batch());
        int done = 0;
        for (Round round : targets) {
            boolean deleted = round.sessionId() != null
                    ? sessions.delete(round.sessionId())
                    : sessions.deleteByKey(round.sessionKey());
            if (deleted && rounds.markSessionCleaned(round.id())) {
                done++;
                log.info("끝난 라운드의 회차를 정리했다 round={} session={}", round.id(), round.sessionId());
            }
        }
        pruneRows();
        return done;
    }

    private void pruneRows() {
        int deleted;
        do {
            deleted = rounds.deleteOld(properties.result().retain(), ROW_CHUNK);
        } while (deleted == ROW_CHUNK);
    }
}
