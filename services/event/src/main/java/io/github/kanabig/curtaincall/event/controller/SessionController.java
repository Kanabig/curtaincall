package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.dto.SessionDetail;
import io.github.kanabig.curtaincall.event.service.SessionQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SessionController {

    private final SessionQueryService service;

    public SessionController(SessionQueryService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/sessions/{id}")
    public SessionDetail getSession(@PathVariable long id) {
        return service.get(id);
    }
}
