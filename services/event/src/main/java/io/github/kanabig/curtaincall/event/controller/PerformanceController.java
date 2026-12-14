package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PerformanceDetail;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.SessionDetail;
import io.github.kanabig.curtaincall.event.service.PerformanceQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** [EVT-5] 공연·회차 조회. 공개 경로라 인증 헤더를 보지 않는다. */
@RestController
public class PerformanceController {

    private final PerformanceQueryService service;

    public PerformanceController(PerformanceQueryService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/performances/{id}")
    public PerformanceDetail get(@PathVariable long id) {
        return service.get(id);
    }

    @GetMapping("/api/v1/sessions/{id}")
    public SessionDetail getSession(@PathVariable long id) {
        return service.getSession(id);
    }
}
