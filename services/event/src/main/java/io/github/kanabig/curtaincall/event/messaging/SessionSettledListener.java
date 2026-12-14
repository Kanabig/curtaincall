package io.github.kanabig.curtaincall.event.messaging;

import io.github.kanabig.curtaincall.event.service.SessionAdminService;
import io.github.kanabig.curtaincall.outbox.config.OutboxAutoConfiguration;
import io.github.kanabig.curtaincall.outbox.consumer.IdempotentConsumer;
import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** reservation.session의 SessionSettled를 받아 닫는 회차를 CLOSED로 바꾼다. 같은 토픽의 다른 이벤트는 넘긴다. */
@Component
public class SessionSettledListener {

    static final String SESSION_SETTLED = "SessionSettled";

    private final IdempotentConsumer consumer;
    private final SessionAdminService sessions;

    public SessionSettledListener(IdempotentConsumer consumer, SessionAdminService sessions) {
        this.consumer = consumer;
        this.sessions = sessions;
    }

    @KafkaListener(
            topics = "${curtaincall.topics.reservation-session:reservation.session}",
            groupId = "event",
            containerFactory = OutboxAutoConfiguration.LISTENER_CONTAINER_FACTORY)
    void onReservationSessionEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        consumer.consume(record, ack, this::handle);
    }

    private void handle(EventEnvelope envelope) {
        if (SESSION_SETTLED.equals(envelope.eventType())) {
            sessions.settle(number(envelope, "sessionId"), number(envelope, "closingVersion"));
        }
    }

    private static long number(EventEnvelope envelope, String field) {
        JsonNode value = envelope.payload() == null ? null : envelope.payload().get(field);
        if (value == null || !value.canConvertToLong()) {
            throw new IllegalArgumentException("SessionSettled에 " + field + "가 없다: eventId=" + envelope.eventId());
        }
        return value.asLong();
    }
}
