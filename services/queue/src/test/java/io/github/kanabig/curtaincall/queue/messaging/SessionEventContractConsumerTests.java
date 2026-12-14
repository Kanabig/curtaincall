package io.github.kanabig.curtaincall.queue.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.queue.repository.SessionConf;
import io.github.kanabig.curtaincall.queue.repository.SessionConf.Type;
import io.github.kanabig.curtaincall.testsupport.EventContract;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** event.session의 performanceId·venueId를 읽지 않는다. 두 필드는 KOPIS를 지울 때 버전을 올리지 않고 뺀다. */
class SessionEventContractConsumerTests {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SessionEventListener listener = new SessionEventListener(mapper, null);

    @ParameterizedTest
    @ValueSource(strings = {"SessionCreated", "SessionUpdated", "SessionClosing", "SessionClosed"})
    @DisplayName("performanceId·venueId가 없어도 결과가 같다")
    void ignoresPerformanceFields(String golden) {
        String original = EventContract.golden(golden);
        ObjectNode stripped = (ObjectNode) mapper.readTree(original);
        ObjectNode payload = (ObjectNode) stripped.get("payload");
        assertThat(payload.remove("performanceId")).isNotNull();
        assertThat(payload.remove("venueId")).isNotNull();

        assertThat(listener.parse(stripped.toString())).isEqualTo(listener.parse(original));
    }

    @Test
    @DisplayName("좌석 템플릿 회차의 SessionCreated로 conf를 만든다")
    void readsTemplateSession() {
        SessionConf conf = listener.parse(EventContract.golden("SessionCreatedFromTemplate"));

        assertThat(conf.type()).isEqualTo(Type.UPSERT);
        assertThat(conf.sessionId()).isEqualTo(101);
        assertThat(conf.admissionPerSecond()).isEqualTo(10);
        assertThat(conf.maxActiveUsers()).isEqualTo(100);
    }
}
