package io.github.kanabig.curtaincall.round.controller;

import io.github.kanabig.curtaincall.round.dto.MyResultResponse;
import io.github.kanabig.curtaincall.round.dto.RoundSummaryResponse;
import io.github.kanabig.curtaincall.round.service.RoundResultService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** [RND-7] 라운드 결과 조회. 사용자 ID는 gateway가 검증해 넘기는 {@code X-User-Id}이고, 내 결과는 그 사용자의 행만 읽는다. */
@RestController
public class RoundResultController {

    private final RoundResultService service;

    public RoundResultController(RoundResultService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/rounds/{roundId}/results/me")
    public MyResultResponse mine(@PathVariable long roundId, @RequestHeader("X-User-Id") long userId) {
        return service.mine(roundId, userId);
    }

    @GetMapping("/api/v1/rounds/{roundId}/summary")
    public RoundSummaryResponse summary(@PathVariable long roundId, @RequestHeader("X-User-Id") long userId) {
        return service.summary(roundId, userId);
    }
}
