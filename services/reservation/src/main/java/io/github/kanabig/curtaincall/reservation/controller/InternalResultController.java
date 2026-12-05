package io.github.kanabig.curtaincall.reservation.controller;

import io.github.kanabig.curtaincall.reservation.dto.ResultRecordsResponse;
import io.github.kanabig.curtaincall.reservation.service.ResultRecordService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** [RSV-12] 라운드 결과용 읽기 API. gateway가 열지 않는 내부 경로이고, 예매 경로에서는 부르지 않는다. */
@RestController
public class InternalResultController {

    private final ResultRecordService service;

    public InternalResultController(ResultRecordService service) {
        this.service = service;
    }

    @GetMapping("/internal/sessions/{sessionId}/result-records")
    public ResultRecordsResponse records(@PathVariable long sessionId) {
        return service.get(sessionId);
    }
}
