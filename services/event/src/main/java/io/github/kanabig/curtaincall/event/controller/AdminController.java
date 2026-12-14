package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.dto.SessionPayload;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.CreateRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.RegisterPerformanceRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.TemplateCreateRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.UpdateRequest;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.service.KopisAdminService;
import io.github.kanabig.curtaincall.event.service.PerformanceAdminService;
import io.github.kanabig.curtaincall.event.service.PerformanceAdminService.Registered;
import io.github.kanabig.curtaincall.event.service.SessionAdminService;
import io.github.kanabig.curtaincall.event.service.SessionAdminService.Creation;
import jakarta.validation.Valid;
import java.time.Clock;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** [ADM-1~4] 관리자 API. 접근 제한은 {@code AdminWebConfig}가 건다. */
@RestController
public class AdminController {

    private final PerformanceAdminService performances;
    private final SessionAdminService sessions;
    private final KopisAdminService kopis;
    private final KopisProperties properties;
    private final Clock clock;

    public AdminController(
            PerformanceAdminService performances,
            SessionAdminService sessions,
            KopisAdminService kopis,
            KopisProperties properties,
            Clock clock) {
        this.performances = performances;
        this.sessions = sessions;
        this.kopis = kopis;
        this.properties = properties;
        this.clock = clock;
    }

    /** 새로 등록하면 201, 이미 등록된 공연이면 200. */
    @PostMapping("/api/v1/admin/performances")
    public ResponseEntity<Map<String, Object>> registerPerformance(
            @Valid @RequestBody RegisterPerformanceRequest request) {
        Registered r = performances.register(request.kopisId());
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of("id", r.id(), "kopisId", r.kopisId(), "name", r.name(), "venueId", r.venueId()));
    }

    @PostMapping("/api/v1/admin/performances/{id}/sessions")
    public ResponseEntity<SessionPayload> createSession(
            @PathVariable long id,
            @Valid @RequestBody CreateRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return created(sessions.create(id, request, idempotencyKey));
    }

    /** 좌석 템플릿 회차. 새로 만들면 201, 같은 생성 키로 이미 만들었으면 200. */
    @PostMapping("/api/v1/admin/sessions")
    public ResponseEntity<SessionPayload> createTemplateSession(
            @Valid @RequestBody TemplateCreateRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return created(sessions.create(request, idempotencyKey));
    }

    private ResponseEntity<SessionPayload> created(Creation creation) {
        return ResponseEntity.status(creation.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(toPayload(creation.session()));
    }

    /** 생성 응답을 잃은 호출자가 키로 회차를 찾는다. */
    @GetMapping("/api/v1/admin/sessions")
    public SessionPayload findSession(@RequestParam String clientKey) {
        return toPayload(sessions.findByClientKey(clientKey));
    }

    @PostMapping("/api/v1/admin/sessions/{id}/close")
    public SessionPayload closeSession(@PathVariable long id) {
        return toPayload(sessions.close(id));
    }

    @PatchMapping("/api/v1/admin/sessions/{id}")
    public SessionPayload updateSession(@PathVariable long id, @Valid @RequestBody UpdateRequest request) {
        return toPayload(sessions.update(id, request));
    }

    @DeleteMapping("/api/v1/admin/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSession(@PathVariable long id) {
        sessions.delete(id);
    }

    @PostMapping("/api/v1/admin/kopis/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Long> syncKopis() {
        return Map.of("runId", kopis.start());
    }

    private SessionPayload toPayload(SaleSession s) {
        return SessionPayload.of(s, properties.zone(), clock.instant());
    }
}
