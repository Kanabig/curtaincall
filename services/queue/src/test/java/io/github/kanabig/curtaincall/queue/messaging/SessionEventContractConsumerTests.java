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

/** 지금 발행하는 event.session에는 performanceId·venueId가 없다. compaction 토픽에 남은 옛 레코드에는 있어 있어도 결과가 같아야 한다. */
class SessionEventContractConsumerTests {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SessionEventListener listener = new SessionEventListener(mapper, null);

    @ParameterizedTest
    @ValueSource(strings = {"SessionCreated", "SessionUpdated", "SessionClosing", "SessionClosed"})
    @DisplayName("performanceId·venueId가 있는 옛 레코드도 결과가 같다")
    void ignoresPerformanceFields(String golden) {
        String original = EventContract.golden(golden);
        ObjectNode old = (ObjectNode) mapper.readTree(original);
        ObjectNode payload = (ObjectNode) old.get("payload");
        payload.put("performanceId", 7);
        payload.put("venueId", "FC000123-01");

        assertThat(listener.parse(old.toString())).isEqualTo(listener.parse(original));
    }

    @Test
    @DisplayName("좌석 템플릿 회차의 SessionCreated로 conf를 만든다")
    void readsTemplateSession() {
        SessionConf conf = listener.parse(EventContract.golden("SessionCreated"));

        assertThat(conf.type()).isEqualTo(Type.UPSERT);
        assertThat(conf.sessionId()).isEqualTo(101);
        assertThat(conf.admissionPerSecond()).isEqualTo(200);
        assertThat(conf.maxActiveUsers()).isEqualTo(5000);
    }
}
