package io.github.kanabig.curtaincall.queue.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.github.kanabig.curtaincall.queue.QueueIntegrationTest;
import io.github.kanabig.curtaincall.queue.repository.SessionConf;
import io.github.kanabig.curtaincall.queue.repository.SessionConf.Type;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.time.Duration;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;

@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=true",
            "curtaincall.queue.scheduling.enabled=false",
            "curtaincall.jwt.entry-secret=" + QueueIntegrationTest.ENTRY_SECRET
        })
@Import({TestContainersConfig.class, SessionEventListenerTests.Topics.class})
class SessionEventListenerTests extends QueueIntegrationTest {

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    SessionEventListener listener;

    @TestConfiguration(proxyBeanMethods = false)
    static class Topics {
        @Bean
        NewTopic sessionTopic() {
            return TopicBuilder.name("event.session").partitions(1).replicas(1).build();
        }
    }

    private static String envelope(String type, long sid, String occurredAt, String payload) {
        return """
                {"eventId":"%s","eventType":"%s","occurredAt":"%s","aggregateId":"%d","payload":%s}""".formatted(UUID.randomUUID(), type, occurredAt, sid, payload);
    }

    private String created(String occurredAt, int admission) {
        return envelope("SessionCreated", sessionId, occurredAt, """
                {"sessionId":%d,"performanceId":1,"venueId":"FC1","startAt":"2027-01-01T20:00:00+09:00",
                 "saleOpenAt":"2026-12-01T20:00:00+09:00","prices":[{"grade":"R","price":100000}],
                 "admissionPerSecond":%d,"maxActiveUsers":300}""".formatted(sessionId, admission));
    }

    @Test
    @DisplayName("[QUE-1] 회차 이벤트를 소비하면 conf에 오픈 시각과 입장 설정이 들어가고, 같은 메시지가 두 번 와도 같다")
    void consumesAndDedups() {
        String message = created("2026-11-15T10:00:00.000+09:00", 50);

        kafka.send("event.session", String.valueOf(sessionId), message);
        kafka.send("event.session", String.valueOf(sessionId), message);
        kafka.send("event.session", String.valueOf(sessionId), created("2026-11-15T10:00:05.000+09:00", 80));
        kafka.send("event.session", String.valueOf(sessionId), message);

        String key = "q:" + sessionId + ":conf";
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(redis.opsForHash().get(key, "admissionPerSecond")).isEqualTo("80");
        });
        // 마지막에 다시 온 옛 메시지까지 소비된 뒤에도 값이 바뀌지 않는다
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(redis.opsForHash().get(key, "admissionPerSecond")).isEqualTo("80");
        });
        assertThat(redis.opsForHash().get(key, "saleOpenAt")).isEqualTo("1796122800000");
        assertThat(redis.opsForHash().get(key, "maxActiveUsers")).isEqualTo("300");
    }

    @Test
    @DisplayName("compaction으로 SessionSuspended만 남은 회차를 처음부터 읽어도 conf가 만들어지고 중지 상태가 유지된다")
    void suspendedOnlyRebuildsConf() {
        kafka.send(
                "event.session",
                String.valueOf(sessionId),
                envelope("SessionSuspended", sessionId, "2026-11-15T10:00:01.000+09:00", """
                        {"sessionId":%d,"performanceId":1,"venueId":"FC1","startAt":"2027-01-01T20:00:00+09:00",
                         "saleOpenAt":"2026-12-01T20:00:00+09:00","prices":[{"grade":"R","price":100000}],
                         "admissionPerSecond":50,"maxActiveUsers":300}""".formatted(sessionId)));

        String key = "q:" + sessionId + ":conf";
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(redis.opsForHash().get(key, "status")).isEqualTo("CLOSING");
            assertThat(redis.opsForHash().get(key, "saleOpenAt")).isEqualTo("1796122800000");
            assertThat(redis.opsForHash().get(key, "admissionPerSecond")).isEqualTo("50");
            assertThat(redis.opsForHash().get(key, "maxActiveUsers")).isEqualTo("300");
            assertThat(redis.opsForSet().isMember("q:open", String.valueOf(sessionId)))
                    .isFalse();
        });
    }

    @Test
    @DisplayName("compaction으로 중지 뒤의 SessionUpdated만 남아도 status로 중지가 복원되고, 이후 수정으로 풀리지 않는다")
    void suspendedStatusOnUpdatedRestoresSuspension() {
        kafka.send("event.session", String.valueOf(sessionId), updated("2026-11-15T10:00:02.000+09:00", "SUSPENDED"));
        // 순서가 뒤집혀 늦게 온 판매 중 상태는 ver가 커도 중지를 풀지 않는다
        kafka.send("event.session", String.valueOf(sessionId), updated("2026-11-15T10:00:03.000+09:00", "ON_SALE"));

        String key = "q:" + sessionId + ":conf";
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(redis.opsForHash().get(key, "status")).isEqualTo("CLOSING");
            assertThat(redis.opsForHash().get(key, "admissionPerSecond")).isEqualTo("50");
        });
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(redis.opsForHash().get(key, "status")).isEqualTo("CLOSING");
            assertThat(redis.opsForSet().isMember("q:open", String.valueOf(sessionId)))
                    .isFalse();
        });
    }

    @Test
    @DisplayName("status가 SUSPENDED인 생성·수정 이벤트는 중지로, 그 밖의 status와 status 없는 옛 메시지는 설정 반영으로 읽는다")
    void parseByStatus() {
        String at = "2026-11-15T10:00:00.000+09:00";
        assertThat(listener.parse(updated(at, "SUSPENDED")).type()).isEqualTo(Type.CLOSE);
        assertThat(listener.parse(updated(at, "CLOSED")).type()).isEqualTo(Type.UPSERT);
        assertThat(listener.parse(created(at, 50)).type()).isEqualTo(Type.UPSERT);
    }

    private String updated(String occurredAt, String status) {
        return envelope("SessionUpdated", sessionId, occurredAt, """
                {"sessionId":%d,"saleOpenAt":"2026-12-01T20:00:00+09:00",
                 "admissionPerSecond":50,"maxActiveUsers":300,"status":"%s"}""".formatted(sessionId, status));
    }

    @Test
    @DisplayName("SessionSuspended를 소비하면 판매 중 집합에서 빠지고 상태가 CLOSING이 된다")
    void consumesSuspended() {
        kafka.send("event.session", String.valueOf(sessionId), created("2026-11-15T10:00:00.000+09:00", 50));
        kafka.send(
                "event.session",
                String.valueOf(sessionId),
                envelope(
                        "SessionSuspended",
                        sessionId,
                        "2026-11-15T10:00:01.000+09:00",
                        "{\"sessionId\":" + sessionId + "}"));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(redis.opsForHash().get("q:" + sessionId + ":conf", "status"))
                    .isEqualTo("CLOSING");
            assertThat(redis.opsForSet().isMember("q:open", String.valueOf(sessionId)))
                    .isFalse();
        });
    }

    @Test
    @DisplayName("SessionClosing은 SessionSuspended와 같이 닫기로 읽는다")
    void closingIsClose() {
        String closing = envelope(
                "SessionClosing",
                sessionId,
                "2026-11-15T10:00:00.000+09:00",
                "{\"sessionId\":" + sessionId + ",\"closingVersion\":1}");

        assertThat(listener.parse(closing).type()).isEqualTo(Type.CLOSE);
    }

    @Test
    @DisplayName("SessionClosed도 닫기로 읽는다. compaction 뒤에는 SessionClosing 대신 이것만 남을 수 있다")
    void closedIsClose() {
        String closed = envelope(
                "SessionClosed",
                sessionId,
                "2026-11-15T10:00:00.000+09:00",
                "{\"sessionId\":" + sessionId + ",\"closingVersion\":1}");

        assertThat(listener.parse(closed).type()).isEqualTo(Type.CLOSE);
    }

    @Test
    @DisplayName("봉투를 읽을 수 없거나 설정 값이 잘못된 이벤트는 재시도 없는 예외로 처리한다")
    void invalidEventsAreNotRetryable() {
        assertThatThrownBy(() -> listener.parse("not json")).isInstanceOf(InvalidSessionEventException.class);
        assertThatThrownBy(() -> listener.parse("{\"eventType\":\"SessionCreated\"}"))
                .isInstanceOf(InvalidSessionEventException.class);
        String zeroAdmission = created("2026-11-15T10:00:00.000+09:00", 0);
        assertThatThrownBy(() -> listener.parse(zeroAdmission)).isInstanceOf(InvalidSessionEventException.class);
    }

    @Test
    @DisplayName("중지 이벤트의 전체 값이 잘못돼도 중지는 값 없이 적용한다")
    void suspendWithBadValuesStillSuspends() {
        SessionConf conf = listener.parse(envelope("SessionSuspended", 7, "2026-11-15T10:00:00.000+09:00", """
                {"sessionId":7,"saleOpenAt":"not-a-time","admissionPerSecond":0,"maxActiveUsers":300}"""));

        assertThat(conf.type()).isEqualTo(Type.CLOSE);
        assertThat(conf.saleOpenAtMs()).isZero();
        assertThat(conf.admissionPerSecond()).isZero();
    }

    @Test
    @DisplayName("대기열이 쓰지 않는 이벤트 타입은 무시하고, 생성 이벤트의 발생 시각 ms를 버전으로 쓴다")
    void parse() {
        assertThat(listener.parse(envelope("SomethingElse", 1, "2026-11-15T10:00:00.000+09:00", "{}")))
                .isNull();
        SessionConf conf = listener.parse(created("2026-11-15T10:00:00.123+09:00", 50));
        assertThat(conf.type()).isEqualTo(Type.UPSERT);
        assertThat(conf.version()).isEqualTo(1_794_704_400_123L);
    }
}
