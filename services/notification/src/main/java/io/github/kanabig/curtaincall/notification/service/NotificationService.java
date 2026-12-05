package io.github.kanabig.curtaincall.notification.service;

import io.github.kanabig.curtaincall.notification.client.EventClient;
import io.github.kanabig.curtaincall.notification.client.TicketInfo;
import io.github.kanabig.curtaincall.notification.client.UserClient;
import io.github.kanabig.curtaincall.notification.client.UserContact;
import io.github.kanabig.curtaincall.notification.config.NotificationProperties;
import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * [NTF-1] reservation.order 이벤트를 메일로 보낸다. 이메일은 user에서, 공연명·일시·좌석 표기는 event에서 조회한다.
 *
 * <p>예외는 삼키지 않는다. 호출하는 IdempotentConsumer의 트랜잭션이 롤백되어 processed_event 기록이 사라지고, 컨테이너의 백오프 재시도와 DLT가 이어받는다.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final UserClient userClient;
    private final EventClient eventClient;
    private final JavaMailSender mailSender;
    private final NotificationProperties properties;

    public NotificationService(
            UserClient userClient,
            EventClient eventClient,
            JavaMailSender mailSender,
            NotificationProperties properties) {
        this.userClient = userClient;
        this.eventClient = eventClient;
        this.mailSender = mailSender;
        this.properties = properties;
    }

    public void handle(EventEnvelope envelope) {
        JsonNode payload = envelope.payload();
        Template template = switch (envelope.eventType()) {
            case "ReservationConfirmed" -> new Template("[curtaincall] 예매가 확정되었습니다", "예매가 확정되었습니다.");
            case "ReservationCancelled" -> new Template("[curtaincall] 예매가 취소되었습니다", "예매가 취소되고 결제 금액이 환불되었습니다.");
            case "OrderRefunded" -> new Template("[curtaincall] 결제 금액이 환불되었습니다", "선택하신 좌석을 확보하지 못해 결제 금액이 전액 환불되었습니다.");
            default -> null;
        };
        if (template == null || payload == null || !payload.hasNonNull("userId")) {
            log.info("메일 대상이 아닌 이벤트를 건너뛴다: eventId={} type={}", envelope.eventId(), envelope.eventType());
            return;
        }
        UserContact contact = userClient.fetch(payload.get("userId").asLong());
        if (contact.email() == null || contact.email().isBlank()) {
            log.info("이메일이 없는 사용자라 메일을 건너뛴다: eventId={} type={}", envelope.eventId(), envelope.eventType());
            return;
        }

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(contact.email());
        message.setSubject(template.subject());
        List<Long> seatIds = seatIds(payload);
        message.setText(MailBody.of(
                template.lead(),
                payload,
                ticketInfo(payload, seatIds),
                seatIds.size(),
                "ReservationConfirmed".equals(envelope.eventType())));
        mailSender.send(message);
        log.info("메일을 보냈다: eventId={} type={}", envelope.eventId(), envelope.eventType());
    }

    /** 공연 정보는 부가 정보다. 조회에 실패해도 메일은 보낸다. */
    private TicketInfo ticketInfo(JsonNode payload, List<Long> seatIds) {
        if (!payload.hasNonNull("sessionId")) {
            return null;
        }
        try {
            return eventClient.ticketInfo(payload.get("sessionId").asLong(), seatIds);
        } catch (RuntimeException e) {
            log.warn("공연 정보를 조회하지 못해 빼고 보낸다: sessionId={}", payload.get("sessionId"), e);
            return null;
        }
    }

    private static List<Long> seatIds(JsonNode payload) {
        List<Long> ids = new ArrayList<>();
        // 이전 OrderRefunded에는 seatIds가 없다
        payload.path("seatIds").forEach(seat -> ids.add(seat.asLong()));
        return ids;
    }

    private record Template(String subject, String lead) {}
}
