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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** [PRA-2] 연습 시작·조회·중지. gateway가 관리자만 통과시킨다. */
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
    public PracticeStartResponse start(@Valid @RequestBody PracticeRequest request) {
        return practices.start(request);
    }

    @GetMapping("/api/v1/practice/{practiceId}")
    public PracticeStatusResponse get(@PathVariable String practiceId) {
        return practices.get(practiceId);
    }

    @DeleteMapping("/api/v1/practice/{practiceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String practiceId) {
        practices.delete(practiceId);
    }
}
