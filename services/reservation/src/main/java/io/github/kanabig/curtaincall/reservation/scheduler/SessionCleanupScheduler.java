package io.github.kanabig.curtaincall.reservation.scheduler;

import io.github.kanabig.curtaincall.reservation.service.SessionCleanupService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** [RND-8] 삭제된 회차의 기록을 주기적으로 정리한다. */
@Component
@ConditionalOnProperty(
        prefix = "curtaincall.cleanup.scheduler",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class SessionCleanupScheduler {

    private final SessionCleanupService service;

    public SessionCleanupScheduler(SessionCleanupService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${curtaincall.cleanup.scheduler.interval:10s}")
    void run() {
        service.cleanDue();
    }
}
