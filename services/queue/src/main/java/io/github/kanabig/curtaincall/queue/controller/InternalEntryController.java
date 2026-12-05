package io.github.kanabig.curtaincall.queue.controller;

import io.github.kanabig.curtaincall.queue.dto.EntryRecord;
import io.github.kanabig.curtaincall.queue.service.EntryRecordService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** [RSV-12] 라운드 결과용 읽기 API. gateway가 열지 않는 내부 경로이고, 예매 경로에서는 부르지 않는다. */
@RestController
public class InternalEntryController {

    private final EntryRecordService service;

    public InternalEntryController(EntryRecordService service) {
        this.service = service;
    }

    /** 회차의 사용자별 진입·입장 시각. 기록이 없으면 빈 목록이다. */
    @GetMapping("/internal/sessions/{sessionId}/queue-entries")
    public List<EntryRecord> entries(@PathVariable long sessionId) {
        return service.entries(sessionId);
    }
}
