package io.github.kanabig.curtaincall.reservation.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.kanabig.curtaincall.reservation.InventoryIntegrationTest;
import io.github.kanabig.curtaincall.reservation.service.SeatInventoryService;
import io.github.kanabig.curtaincall.reservation.service.SessionCleanupService;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;

/** [EVT-9] 회차 이벤트 소비는 PENDING·DELETED 상태 행만 남기고 event를 부르지 않는다. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=true",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.cleanup.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
@Import(SessionEventListenerTests.Topics.class)
class SessionEventListenerTests extends InventoryIntegrationTest {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    KafkaAdmin kafkaAdmin;

    @Autowired
    SeatInventoryService inventory;

    @Autowired
    SessionCleanupService cleanup;

    @TestConfiguration(proxyBeanMethods = false)
    static class Topics {
        @Bean
        NewTopic sessionTopic() {
            return TopicBuilder.name("event.session").partitions(1).replicas(1).build();
        }
    }

    @Test
    @DisplayName("같은 이벤트가 두 번 와도 상태 행은 하나이고 event는 부르지 않는다")
    void duplicateEventCreatesOnePendingRow() throws Exception {
        String envelope = sessionCreated(UUID.randomUUID().toString(), 101L);

        kafkaTemplate.send("event.session", "101", envelope).get();
        kafkaTemplate.send("event.session", "101", envelope).get();
        // 뒤에 보낸 다른 회차가 처리되면 앞의 두 레코드도 소비가 끝난 것이다
        kafkaTemplate
                .send("event.session", "102", sessionCreated(UUID.randomUUID().toString(), 102L))
                .get();

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(statuses()).isEqualTo(2));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM session_stock WHERE session_id = 101 AND status = 'PENDING'",
                        Integer.class))
                .isEqualTo(1);
        assertThat(inventoryCount(101L)).isZero();
        verifyNoInteractions(eventClient);
    }

    @Test
    @DisplayName("처리하지 않는 회차 이벤트 타입은 상태 행을 만들지 않는다")
    void ignoresOtherSessionEvents() throws Exception {
        String other = "{\"eventId\":\"" + UUID.randomUUID()
                + "\",\"eventType\":\"SessionArchived\",\"occurredAt\":\"2026-12-01T20:03:11.120+09:00\","
                + "\"aggregateId\":\"301\",\"payload\":{\"sessionId\":301}}";
        kafkaTemplate.send("event.session", "301", other).get();
        kafkaTemplate
                .send("event.session", "302", sessionCreated(UUID.randomUUID().toString(), 302L))
                .get();

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(statuses()).isEqualTo(1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session_stock WHERE session_id = 301", Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("compaction으로 SessionSuspended만 남은 회차도 재고 등록 행이 생기고, 삭제된 회차는 그대로 DELETED다")
    void suspendedOnlyRegistersSession() throws Exception {
        kafkaTemplate.send("event.session", "431", sessionSuspended(431L)).get();
        kafkaTemplate.send("event.session", "432", sessionDeleted(432L)).get();
        kafkaTemplate.send("event.session", "432", sessionSuspended(432L)).get();
        awaitMarker(499L);

        assertThat(statusOf(431L)).isEqualTo("PENDING");
        assertThat(statusOf(432L)).isEqualTo("DELETED");
    }

    @Test
    @DisplayName("SessionCreated 없이 SessionUpdated만 받아도 재고 등록 행이 생기고 시작 시각이 채워진다")
    void updatedWithoutCreatedRegistersSession() throws Exception {
        kafkaTemplate.send("event.session", "401", sessionUpdated(401L)).get();
        awaitMarker(499L);

        assertThat(statusOf(401L)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject(
                        "SELECT start_at IS NOT NULL FROM session_stock WHERE session_id = 401", Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("Created → Updated와 Updated → Created 어느 순서로 와도 행은 하나다")
    void eitherOrderRegistersOnce() throws Exception {
        kafkaTemplate
                .send("event.session", "411", sessionCreated(UUID.randomUUID().toString(), 411L))
                .get();
        kafkaTemplate.send("event.session", "411", sessionUpdated(411L)).get();
        kafkaTemplate.send("event.session", "412", sessionUpdated(412L)).get();
        kafkaTemplate
                .send("event.session", "412", sessionCreated(UUID.randomUUID().toString(), 412L))
                .get();
        awaitMarker(499L);

        for (long id : new long[] {411L, 412L}) {
            assertThat(jdbc.queryForObject(
                            "SELECT COUNT(*) FROM session_stock WHERE session_id = ?", Integer.class, id))
                    .isEqualTo(1);
            assertThat(statusOf(id)).isEqualTo("PENDING");
            assertThat(inventoryCount(id)).isZero();
        }
    }

    @Test
    @DisplayName("SessionDeleted 뒤에 늦게 온 Created·Updated는 재고를 등록하지 않는다")
    void lateEventsDoNotRegisterDeletedSession() throws Exception {
        // 421: 등록 전에 삭제, 422: 등록(PENDING) 뒤 삭제
        kafkaTemplate.send("event.session", "421", sessionDeleted(421L)).get();
        kafkaTemplate.send("event.session", "421", sessionUpdated(421L)).get();
        kafkaTemplate
                .send("event.session", "421", sessionCreated(UUID.randomUUID().toString(), 421L))
                .get();
        kafkaTemplate
                .send("event.session", "422", sessionCreated(UUID.randomUUID().toString(), 422L))
                .get();
        kafkaTemplate.send("event.session", "422", sessionDeleted(422L)).get();
        kafkaTemplate.send("event.session", "422", sessionUpdated(422L)).get();
        awaitMarker(499L);

        assertThat(statusOf(421L)).isEqualTo("DELETED");
        assertThat(statusOf(422L)).isEqualTo("DELETED");
        assertThat(inventoryCount(421L)).isZero();
        assertThat(inventoryCount(422L)).isZero();
    }

    @Test
    @DisplayName("SessionSuspended는 중복돼도, Created·Updated보다 먼저 오거나 뒤에 와도 중지 상태가 남는다")
    void suspensionSurvivesDuplicatesAndReordering() throws Exception {
        // 441: 중지가 먼저(재고·등록 행 없음), 442: 등록 뒤 중지와 중복, 이후 늦은 수정
        kafkaTemplate.send("event.session", "441", sessionSuspended(441L)).get();
        kafkaTemplate
                .send("event.session", "441", sessionCreated(UUID.randomUUID().toString(), 441L))
                .get();
        kafkaTemplate.send("event.session", "441", sessionUpdated(441L)).get();
        kafkaTemplate
                .send("event.session", "442", sessionCreated(UUID.randomUUID().toString(), 442L))
                .get();
        String suspended = sessionSuspended(442L);
        kafkaTemplate.send("event.session", "442", suspended).get();
        kafkaTemplate.send("event.session", "442", suspended).get();
        kafkaTemplate.send("event.session", "442", sessionUpdated(442L)).get();
        awaitMarker(499L);

        for (long id : new long[] {441L, 442L}) {
            assertThat(suspendedOf(id)).isTrue();
            assertThat(statusOf(id)).isEqualTo("PENDING");
        }
        assertThat(suspendedOf(499L)).isFalse();
    }

    @Test
    @DisplayName("compaction으로 중지 뒤의 Updated·Created만 남아도 status로 중지가 복원되고, status 없는 옛 중지 메시지도 그대로 중지다")
    void suspendedStatusRestoresSuspension() throws Exception {
        kafkaTemplate
                .send("event.session", "451", withStatus(sessionUpdated(451L), "SUSPENDED"))
                .get();
        kafkaTemplate
                .send(
                        "event.session",
                        "452",
                        withStatus(sessionCreated(UUID.randomUUID().toString(), 452L), "SUSPENDED"))
                .get();
        kafkaTemplate
                .send("event.session", "453", withStatus(sessionUpdated(453L), "ON_SALE"))
                .get();
        kafkaTemplate.send("event.session", "454", sessionSuspended(454L)).get();
        awaitMarker(499L);

        assertThat(suspendedOf(451L)).isTrue();
        assertThat(suspendedOf(452L)).isTrue();
        assertThat(suspendedOf(453L)).isFalse();
        assertThat(suspendedOf(454L)).isTrue();
        assertThat(jdbc.queryForObject(
                        "SELECT start_at IS NOT NULL FROM session_stock WHERE session_id = 451", Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("SessionClosing은 중지와 같이 닫힘을 남기고 closingVersion을 저장한다")
    void closingKeepsVersion() throws Exception {
        String closing = sessionSuspended(461L)
                .replace("SessionSuspended", "SessionClosing")
                .replace("\"startAt\"", "\"closingVersion\":9,\"startAt\"");
        kafkaTemplate.send("event.session", "461", closing).get();
        awaitMarker(499L);

        assertThat(suspendedOf(461L)).isTrue();
        assertThat(jdbc.queryForObject("SELECT closing_version FROM session_stock WHERE session_id = 461", Long.class))
                .isEqualTo(9L);
    }

    @Test
    @DisplayName("SessionClosed만 남은 회차도 재고를 등록하고 닫는다. 완료를 다시 알릴 버전은 저장하지 않는다")
    void closedAloneRegistersAndCloses() throws Exception {
        String closed = sessionSuspended(471L)
                .replace("SessionSuspended", "SessionClosed")
                .replace("\"startAt\"", "\"closingVersion\":1,\"startAt\"");
        kafkaTemplate.send("event.session", "471", closed).get();
        awaitMarker(499L);

        assertThat(suspendedOf(471L)).isTrue();
        assertThat(jdbc.queryForObject("SELECT closing_version FROM session_stock WHERE session_id = 471", Long.class))
                .isNull();
    }

    @Test
    @DisplayName("오프셋을 처음으로 되돌려 다시 읽어도 삭제된 회차의 재고는 되살아나지 않는다")
    void offsetResetDoesNotReviveDeletedSession() throws Exception {
        long sessionId = 481L;
        doReturn(seatMap(5)).when(eventClient).fetchSeatMap(sessionId);
        String createdId = UUID.randomUUID().toString();
        kafkaTemplate
                .send("event.session", "481", sessionCreated(createdId, sessionId))
                .get();
        awaitMarker(491L);
        inventory.processPending();
        assertThat(inventoryCount(sessionId)).isEqualTo(5);
        kafkaTemplate.send("event.session", "481", sessionUpdated(sessionId)).get();
        kafkaTemplate.send("event.session", "481", sessionDeleted(sessionId)).get();
        awaitMarker(492L);
        cleanup.cleanDue();
        assertThat(statusOf(sessionId)).isEqualTo("DELETED");
        assertThat(inventoryCount(sessionId)).isZero();

        // Created의 처리 기록만 보존 기간이 지나고 SessionDeleted의 기록은 남은 상태. 삭제는 다시 적용되지 않아 마커만이 막는다
        assertThat(jdbc.update("DELETE FROM processed_event WHERE event_id = ?", createdId))
                .isEqualTo(1);
        replayFromBeginning(493L);
        // 처리 기록이 다시 생겼으면 실제로 다시 읽은 것이다
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM processed_event WHERE event_id = ?", Integer.class, createdId))
                .isEqualTo(1);
        assertStillDeleted(sessionId);

        // 처리 기록이 모두 지난 상태. 전부 다시 적용해도 같다
        jdbc.update("DELETE FROM processed_event");
        replayFromBeginning(494L);
        assertStillDeleted(sessionId);
    }

    private void assertStillDeleted(long sessionId) {
        inventory.processPending();
        cleanup.cleanDue();
        assertThat(statusOf(sessionId)).isEqualTo("DELETED");
        assertThat(inventoryCount(sessionId)).isZero();
    }

    /** reservation 컨슈머 그룹의 event.session 오프셋을 처음으로 되돌리고 끝까지 다시 읽게 한다. */
    private void replayFromBeginning(long markerId) throws Exception {
        listeners.getListenerContainers().forEach(MessageListenerContainer::stop);
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            TopicPartition partition = new TopicPartition("event.session", 0);
            // 컨슈머가 그룹을 떠난 직후에는 오프셋 변경이 거절될 수 있다
            await().atMost(Duration.ofSeconds(20))
                    .ignoreExceptions()
                    .untilAsserted(() -> admin.alterConsumerGroupOffsets(
                                    "reservation", Map.of(partition, new OffsetAndMetadata(0)))
                            .all()
                            .get());
        } finally {
            listeners.getListenerContainers().forEach(MessageListenerContainer::start);
        }
        awaitMarker(markerId);
    }

    private static String withStatus(String envelope, String status) {
        // 끝의 "}}"를 떼고 payload 마지막 필드로 status를 붙인다
        return envelope.substring(0, envelope.length() - 2) + ",\"status\":\"" + status + "\"}}";
    }

    private Boolean suspendedOf(long sessionId) {
        return jdbc.queryForObject(
                "SELECT suspended FROM session_stock WHERE session_id = ?", Boolean.class, sessionId);
    }

    /** 뒤에 보낸 마커 회차가 처리되면 같은 파티션의 앞선 레코드도 모두 소비된 것이다. */
    private void awaitMarker(long markerId) throws Exception {
        kafkaTemplate
                .send(
                        "event.session",
                        String.valueOf(markerId),
                        sessionCreated(UUID.randomUUID().toString(), markerId))
                .get();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(statusOf(markerId)).isEqualTo("PENDING"));
    }

    private String statusOf(long sessionId) {
        return jdbc
                .query("SELECT status FROM session_stock WHERE session_id = ?", (rs, i) -> rs.getString(1), sessionId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private static String sessionUpdated(long sessionId) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"SessionUpdated\","
                + "\"occurredAt\":\"2026-12-01T20:03:11.120+09:00\",\"aggregateId\":\"" + sessionId
                + "\",\"payload\":{\"sessionId\":" + sessionId + ",\"startAt\":\"2026-12-24T19:00:00+09:00\"}}";
    }

    private static String sessionSuspended(long sessionId) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"SessionSuspended\","
                + "\"occurredAt\":\"2026-12-01T20:03:11.120+09:00\",\"aggregateId\":\"" + sessionId
                + "\",\"payload\":{\"sessionId\":" + sessionId + ",\"startAt\":\"2026-12-24T19:00:00+09:00\"}}";
    }

    private static String sessionDeleted(long sessionId) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"SessionDeleted\","
                + "\"occurredAt\":\"2026-12-01T20:03:11.120+09:00\",\"aggregateId\":\"" + sessionId
                + "\",\"payload\":{\"sessionId\":" + sessionId + "}}";
    }

    private int statuses() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM session_stock", Integer.class);
    }

    private static String sessionCreated(String eventId, long sessionId) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"SessionCreated\","
                + "\"occurredAt\":\"2026-12-01T20:03:11.120+09:00\",\"aggregateId\":\"" + sessionId
                + "\",\"payload\":{\"sessionId\":" + sessionId + "}}";
    }
}
