package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.config.KopisProperties;
import io.github.kanabig.curtaincall.event.dto.PerformanceQueryDtos.PerformancePage;
import io.github.kanabig.curtaincall.event.dto.PerformanceState;
import io.github.kanabig.curtaincall.event.dto.PracticeSessionView;
import io.github.kanabig.curtaincall.event.dto.RegistrationCandidates.CandidatePage;
import io.github.kanabig.curtaincall.event.dto.SessionPayload;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.CreateRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.PracticeRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.RegisterPerformanceRequest;
import io.github.kanabig.curtaincall.event.dto.SessionRequests.UpdateRequest;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import io.github.kanabig.curtaincall.event.service.KopisAdminService;
import io.github.kanabig.curtaincall.event.service.PerformanceAdminService;
import io.github.kanabig.curtaincall.event.service.PerformanceAdminService.Registered;
import io.github.kanabig.curtaincall.event.service.PerformanceQueryService;
import io.github.kanabig.curtaincall.event.service.PracticeSessionService;
import io.github.kanabig.curtaincall.event.service.SessionAdminService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** [ADM-1~4] 관리자 API. 접근 제한은 {@code AdminWebConfig}가 건다. */
@RestController
public class AdminController {

    private final PerformanceAdminService performances;
    private final SessionAdminService sessions;
    private final PracticeSessionService practice;
    private final KopisAdminService kopis;
    private final KopisProperties properties;
    private final PerformanceQueryService queries;
    private final Clock clock;

    public AdminController(
            PerformanceAdminService performances,
            SessionAdminService sessions,
            PracticeSessionService practice,
            KopisAdminService kopis,
            KopisProperties properties,
            PerformanceQueryService queries,
            Clock clock) {
        this.performances = performances;
        this.sessions = sessions;
        this.practice = practice;
        this.kopis = kopis;
        this.properties = properties;
        this.queries = queries;
        this.clock = clock;
    }

    /** 등록된 공연 목록. 일반 조회와 달리 ADMIN만 호출한다. */
    @GetMapping("/api/v1/admin/performances")
    public PerformancePage listPerformances(
            @RequestParam(required = false) PerformanceState state,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + PerformanceQueryService.DEFAULT_SIZE) int size) {
        return queries.listForAdmin(state, keyword, page, size);
    }

    /** 등록 후보. 동기화된 공연 전체를 등록 가능 여부·사유와 함께 준다. DB만 읽는다. */
    @GetMapping("/api/v1/admin/performances/candidates")
    public CandidatePage candidates(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + PerformanceQueryService.DEFAULT_SIZE) int size) {
        return performances.candidates(keyword, page, size);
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
    @ResponseStatus(HttpStatus.CREATED)
    public SessionPayload createSession(@PathVariable long id, @Valid @RequestBody CreateRequest request) {
        return toPayload(sessions.create(id, request));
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

    @PostMapping("/api/v1/admin/sessions/{id}/suspend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void suspendSession(@PathVariable long id) {
        sessions.suspend(id);
    }

    /** [PRA-1] demo-bot이 만든다. 같은 소유자의 이전 연습 회차는 같은 요청에서 지운다. */
    @PostMapping("/api/v1/admin/practice-sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public PracticeSessionView createPracticeSession(@Valid @RequestBody PracticeRequest request) {
        return practice.create(request);
    }

    @DeleteMapping("/api/v1/admin/practice-sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePracticeSession(@PathVariable long id) {
        practice.delete(id);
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
