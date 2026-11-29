package io.github.kanabig.curtaincall.notification.client;

import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** [NTF-1] event 서비스 내부 API. 실패는 예외로 올려 보내고, 공연 정보 없이 보낼지는 호출자가 정한다. */
@Component
public class EventClient {

    private final RestClient restClient;

    public EventClient(@Qualifier("eventRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public TicketInfo ticketInfo(long sessionId, List<Long> seatIds) {
        TicketInfo info = restClient
                .get()
                .uri(builder -> builder.path("/internal/sessions/{id}/ticket-info")
                        .queryParam("seatIds", seatIds.toArray())
                        .build(sessionId))
                .retrieve()
                .body(TicketInfo.class);
        if (info == null || info.performanceName() == null || info.startAt() == null || info.seats() == null) {
            throw new IllegalStateException("event 응답에 공연 정보가 없다: sessionId=" + sessionId);
        }
        return info;
    }
}
