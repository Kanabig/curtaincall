package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.event.dto.SessionDetail;
import io.github.kanabig.curtaincall.event.dto.SessionPayload;
import io.github.kanabig.curtaincall.event.error.EventErrorCode;
import io.github.kanabig.curtaincall.event.repository.SessionRepository;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 회차 한 건 조회. 삭제한 회차는 없는 것으로 본다. */
@Service
public class SessionQueryService {

    private final SessionRepository sessions;
    private final Clock clock;

    public SessionQueryService(SessionRepository sessions, Clock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public SessionDetail get(long id) {
        SessionPayload s = sessions.find(id)
                .map(found -> SessionPayload.of(found, clock.getZone(), clock.instant()))
                .orElseThrow(() -> new BusinessException(EventErrorCode.SESSION_NOT_FOUND));
        return new SessionDetail(
                s.sessionId(),
                s.startAt(),
                s.saleOpenAt(),
                s.status(),
                s.prices(),
                s.admissionPerSecond(),
                s.maxActiveUsers());
    }
}
