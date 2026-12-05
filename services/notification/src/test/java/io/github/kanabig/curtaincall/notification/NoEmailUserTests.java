package io.github.kanabig.curtaincall.notification;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.kanabig.curtaincall.notification.client.EventClient;
import io.github.kanabig.curtaincall.notification.client.UserClient;
import io.github.kanabig.curtaincall.notification.client.UserContact;
import io.github.kanabig.curtaincall.notification.config.NotificationProperties;
import io.github.kanabig.curtaincall.notification.service.NotificationService;
import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import tools.jackson.databind.json.JsonMapper;

/** 이메일이 없는 사용자(게스트)는 메일 대상이 아니다. 예외 없이 건너뛰어야 DLT로 가지 않는다. */
class NoEmailUserTests {

    @Test
    @DisplayName("user 응답의 email이 null이면 메일을 보내지 않고 정상 반환한다")
    void skipsUserWithoutEmail() throws Exception {
        UserClient users = mock(UserClient.class);
        JavaMailSender mail = mock(JavaMailSender.class);
        when(users.fetch(7L)).thenReturn(new UserContact(7L, null, "guest"));
        NotificationService service =
                new NotificationService(users, mock(EventClient.class), mail, mock(NotificationProperties.class));
        EventEnvelope envelope = mock(EventEnvelope.class);
        when(envelope.eventType()).thenReturn("ReservationConfirmed");
        when(envelope.payload()).thenReturn(JsonMapper.builder().build().readTree("{\"userId\":7}"));

        service.handle(envelope);

        verify(users).fetch(7L);
        verifyNoInteractions(mail);
    }
}
