package io.github.kanabig.curtaincall.user.service;

import io.github.kanabig.curtaincall.user.config.UserProperties;
import io.github.kanabig.curtaincall.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** [USR-5] 마지막 활동 뒤 일정 기간이 지난 GUEST 계정을 지운다. 한 번에 지우는 양을 나눠 락을 오래 잡지 않는다. */
@Component
public class GuestCleanup {

    static final int CHUNK = 1000;
    private static final Logger log = LoggerFactory.getLogger(GuestCleanup.class);

    private final UserRepository repository;
    private final UserProperties properties;
    private final Clock clock;
    private final TransactionTemplate tx;

    public GuestCleanup(UserRepository repository, UserProperties properties, Clock clock, TransactionTemplate tx) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
        this.tx = tx;
    }

    @Scheduled(cron = "${curtaincall.user.guest.cleanup-cron:0 30 4 * * *}")
    public void scheduled() {
        run();
    }

    /** 지운 계정 수를 돌려준다. */
    public int run() {
        Instant before = clock.instant().minus(properties.guest().inactiveAfter());
        int total = 0;
        int deleted;
        do {
            deleted = tx.execute(status -> repository.deleteInactiveGuests(before, CHUNK));
            total += deleted;
        } while (deleted == CHUNK);
        if (total > 0) {
            log.info("비활성 게스트 {}건을 정리했다", total);
        }
        return total;
    }
}
