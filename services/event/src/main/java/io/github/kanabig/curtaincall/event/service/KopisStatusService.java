package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.event.client.KopisClient;
import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.dto.KopisSyncStatusView;
import io.github.kanabig.curtaincall.event.repository.KopisCallLogRepository;
import io.github.kanabig.curtaincall.event.repository.KopisStatusRepository;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

/** ADM-4. 오늘 남은 호출 수와 최근 실행 결과. DB만 읽고 KOPIS는 호출하지 않는다. */
@Service
public class KopisStatusService {

    private final KopisClient client;
    private final KopisCallLogRepository callLog;
    private final KopisStatusRepository runs;
    private final KopisProperties properties;
    private final Clock clock;

    public KopisStatusService(
            KopisClient client,
            KopisCallLogRepository callLog,
            KopisStatusRepository runs,
            KopisProperties properties,
            Clock clock) {
        this.client = client;
        this.callLog = callLog;
        this.runs = runs;
        this.properties = properties;
        this.clock = clock;
    }

    public KopisSyncStatusView status() {
        int remaining = Math.max(0, properties.dailyLimit() - callLog.count(LocalDate.now(clock)));
        return new KopisSyncStatusView(
                client.metered(),
                properties.dailyLimit(),
                remaining,
                properties.syncMaxCalls(),
                runs.latestRun(clock.instant().minus(properties.lockLease())).orElse(null));
    }
}
