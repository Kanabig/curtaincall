package io.github.kanabig.curtaincall.demobot.controller;

import io.github.kanabig.curtaincall.demobot.dto.ConfigResponse;
import io.github.kanabig.curtaincall.demobot.dto.PracticeRequest;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStartResponse;
import io.github.kanabig.curtaincall.demobot.dto.PracticeStatusResponse;
import io.github.kanabig.curtaincall.demobot.service.PracticeService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** [PRA-2] 연습 시작·조회·중지. 사용자는 gateway가 넣어 준 X-User-Id로 구분한다. */
@RestController
public class PracticeController {

    private final PracticeService practices;

    public PracticeController(PracticeService practices) {
        this.practices = practices;
    }

    @GetMapping("/api/v1/practice/config")
    public ConfigResponse config() {
        return practices.config();
    }

    @PostMapping("/api/v1/practice")
    @ResponseStatus(HttpStatus.CREATED)
    public PracticeStartResponse start(
            @RequestHeader("X-User-Id") long userId, @Valid @RequestBody PracticeRequest request) {
        return practices.start(userId, request);
    }

    @GetMapping("/api/v1/practice/{practiceId}")
    public PracticeStatusResponse get(@RequestHeader("X-User-Id") long userId, @PathVariable String practiceId) {
        return practices.get(userId, practiceId);
    }

    @DeleteMapping("/api/v1/practice/{practiceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestHeader("X-User-Id") long userId, @PathVariable String practiceId) {
        practices.delete(userId, practiceId);
    }
}
