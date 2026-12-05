package io.github.kanabig.curtaincall.event.scheduler;

import io.github.kanabig.curtaincall.event.service.PracticeSessionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 만료된 연습 회차를 주기적으로 지운다. 여러 인스턴스가 돌아도 행 잠금(SKIP LOCKED)으로 겹치지 않는다. */
@Component
@ConditionalOnProperty(name = "curtaincall.practice.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class PracticePurgeScheduler {

    private final PracticeSessionService practice;

    public PracticePurgeScheduler(PracticeSessionService practice) {
        this.practice = practice;
    }

    @Scheduled(fixedDelayString = "${curtaincall.practice.purge-interval:30s}")
    public void run() {
        practice.purgeExpired();
    }
}
