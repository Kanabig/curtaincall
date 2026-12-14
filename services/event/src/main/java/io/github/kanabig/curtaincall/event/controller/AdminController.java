package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.dto.SessionPayload;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.TemplateCreateRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.UpdateRequest;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.service.SessionAdminService;
import io.github.kanabig.curtaincall.event.service.SessionAdminService.Creation;
import jakarta.validation.Valid;
import java.time.Clock;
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

/** [ADM-2, ADM-3] 회차 관리 API. 접근 제한은 {@code AdminWebConfig}가 건다. */
@RestController
public class AdminController {

    private final SessionAdminService sessions;
    private final Clock clock;

    public AdminController(SessionAdminService sessions, Clock clock) {
        this.sessions = sessions;
        this.clock = clock;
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

    private SessionPayload toPayload(SaleSession s) {
        return SessionPayload.of(s, clock.getZone(), clock.instant());
    }
}
