package io.github.kanabig.curtaincall.reservation.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.when;

import io.github.kanabig.curtaincall.reservation.InventoryIntegrationTest;
import io.github.kanabig.curtaincall.reservation.service.SeatInventoryService;
import io.github.kanabig.curtaincall.testsupport.EventContract;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** event.session의 performanceId·venueId를 읽지 않는다. 두 필드는 KOPIS를 지울 때 버전을 올리지 않고 뺀다. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=true",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.cleanup.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
class SessionEventContractConsumerTests extends InventoryIntegrationTest {

    private static final long WITH_FIELDS = 701;
    private static final long WITHOUT_FIELDS = 702;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    SeatInventoryService inventory;

    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"SessionCreated", "SessionUpdated", "SessionClosing", "SessionClosed"})
    @DisplayName("performanceId·venueId가 없어도 같은 상태 행이 남는다")
    void ignoresPerformanceFields(String golden) throws Exception {
        send(golden, WITH_FIELDS, false);
        send(golden, WITHOUT_FIELDS, true);

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(rows()).isEqualTo(2));
        assertThat(row(WITHOUT_FIELDS)).isEqualTo(row(WITH_FIELDS));
    }

    @Test
    @DisplayName("좌석 템플릿 회차는 배치도의 좌석 수만큼 재고를 만들고 READY가 된다")
    void templateSessionBecomesReady() throws Exception {
        when(eventClient.fetchSeatMap(101)).thenReturn(seatMap(70));

        kafka.send("event.session", "101", EventContract.golden("SessionCreatedFromTemplate"))
                .get();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(rows()).isEqualTo(1));
        inventory.processPending();

        assertThat(row(101).get("status")).isEqualTo("READY");
        assertThat(inventoryCount(101)).isEqualTo(70);
    }

    private void send(String golden, long sessionId, boolean strip) throws Exception {
        ObjectNode envelope = (ObjectNode) mapper.readTree(EventContract.golden(golden));
        envelope.put("eventId", UUID.randomUUID().toString());
        envelope.put("aggregateId", String.valueOf(sessionId));
        ObjectNode payload = (ObjectNode) envelope.get("payload");
        payload.put("sessionId", sessionId);
        if (strip) {
            assertThat(payload.remove("performanceId")).isNotNull();
            assertThat(payload.remove("venueId")).isNotNull();
        }
        kafka.send("event.session", String.valueOf(sessionId), envelope.toString())
                .get();
    }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM session_stock", Integer.class);
    }

    /** 회차 ID와 갱신 시각을 뺀 상태 행. */
    private Map<String, Object> row(long sessionId) {
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM session_stock WHERE session_id = ?", sessionId);
        row.keySet().removeIf(k -> k.equals("session_id") || k.endsWith("_at") && !k.equals("start_at"));
        return row;
    }
}
