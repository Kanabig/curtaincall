package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.dto.KopisSyncStatusView;
import io.github.kanabig.curtaincall.event.service.KopisStatusService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** [ADM-4] 동기화 상태 조회. 접근 제한은 {@code AdminWebConfig}가 건다. */
@RestController
public class KopisStatusController {

    private final KopisStatusService status;

    public KopisStatusController(KopisStatusService status) {
        this.status = status;
    }

    @GetMapping("/api/v1/admin/kopis/sync")
    public KopisSyncStatusView syncStatus() {
        return status.status();
    }
}
