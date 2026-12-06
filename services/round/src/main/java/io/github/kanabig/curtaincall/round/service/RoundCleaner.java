package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.CleanupProperties;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.domain.Phase;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * [RND-8] 끝난 라운드의 회차를 지운다. 회차 삭제는 event가 {@code SessionDeleted}로 알리고 reservation·queue가 재고·주문·대기열을 정리한다. 결과는 round_summary에 따로 있어
 * 정리 뒤에도 남는다.
 *
 * <p>진행 중인 라운드가 대기실이 아니거나 오픈이 임박했으면 하지 않는다(정리가 오픈과 같은 DB·Redis를 다투지 않게 한다). 삭제 호출이 실패하면 표시하지 않아 다음 주기에 다시 한다.
 */
@Service
public class RoundCleaner {

    private static final Logger log = LoggerFactory.getLogger(RoundCleaner.class);

    private final RoundProperties properties;
    private final CleanupProperties cleanup;
    private final RoundRepository rounds;
    private final RoundSessions sessions;

    public RoundCleaner(
            RoundProperties properties, CleanupProperties cleanup, RoundRepository rounds, RoundSessions sessions) {
        if (cleanup.collectGrace().compareTo(RoundRepository.COLLECT_WINDOW) < 0) {
            // 집계 기간 안에 회차를 지우면 아직 모으지 못한 결과의 원본이 사라진다
            throw new IllegalArgumentException(
                    "round.cleanup.collect-grace는 결과 집계 기간(%s) 이상이어야 한다".formatted(RoundRepository.COLLECT_WINDOW));
        }
        this.properties = properties;
        this.cleanup = cleanup;
        this.rounds = rounds;
        this.sessions = sessions;
    }

    @Scheduled(fixedDelayString = "${round.cleanup.interval:30s}")
    void scheduled() {
        try {
            cleanOnce();
        } catch (RuntimeException e) {
            log.warn("라운드 회차 정리 실패 {}", e.toString());
        }
    }

    /** 이번에 회차를 지운 라운드 수. */
    public int cleanOnce() {
        if (!properties.enabled() || !cleanup.enabled() || !quiet()) {
            return 0;
        }
        List<Round> targets = rounds.findCleanable(
                cleanup.keep(),
                properties.result().maxAttempts(),
                cleanup.collectGrace().toMillis(),
                cleanup.batch());
        int done = 0;
        for (Round round : targets) {
            if (!quiet()) {
                break;
            }
            if (sessions.delete(round.sessionId()) && rounds.markSessionCleaned(round.id())) {
                done++;
                log.info("끝난 라운드의 회차를 지웠다 round={} session={}", round.id(), round.sessionId());
            }
        }
        return done;
    }

    /** 라운드가 없거나 대기실이 열려 있고 오픈까지 여유가 있다. */
    private boolean quiet() {
        Optional<Round> active = rounds.findActive();
        if (active.isEmpty()) {
            return true;
        }
        Round round = active.get();
        return round.phase() == Phase.WAITING
                && rounds.opensAfter(round.id(), cleanup.openMargin().toMillis());
    }
}
