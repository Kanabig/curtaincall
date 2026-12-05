package io.github.kanabig.curtaincall.demobot.scheduler;

import io.github.kanabig.curtaincall.demobot.service.PracticeService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PracticePurgeScheduler {

    private final PracticeService practices;

    public PracticePurgeScheduler(PracticeService practices) {
        this.practices = practices;
    }

    @Scheduled(fixedDelay = 60_000)
    void purge() {
        practices.purgeExpired();
    }
}
