package io.github.kanabig.curtaincall.queue.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.redis.testcontainers.RedisContainer;
import io.github.kanabig.curtaincall.queue.QueueIntegrationTest;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=true",
            "curtaincall.queue.scheduling.enabled=false",
            "curtaincall.jwt.entry-secret=" + QueueIntegrationTest.ENTRY_SECRET
        })
@Import({TestContainersConfig.class, SessionEventListenerTests.Topics.class})
class RedisOutageConsumeTests extends QueueIntegrationTest {

    /** 1·2·4초 3회 재시도가 끝나는 시간(명령 타임아웃 포함 약 9초)보다 길게 멈춘다. */
    private static final Duration OUTAGE = Duration.ofSeconds(15);

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    ConsumerFactory<Object, Object> consumers;

    @Autowired
    RedisContainer container;

    @Test
    @DisplayName("[QUE-1] Redis가 멈춘 동안 온 생성·닫기·매진 이벤트는 DLT로 가지 않고 복구 뒤 순서대로 반영된다")
    void appliesAfterRecovery() throws InterruptedException {
        long closed = sessionId + 500_000_000L;
        pause();
        try {
            send("event.session", sessionId, "SessionCreated", "10:00:00", conf(sessionId, 50));
            send("event.session", sessionId, "SessionUpdated", "10:00:01", conf(sessionId, 80));
            send("event.session", closed, "SessionCreated", "10:00:00", conf(closed, 50));
            send("event.session", closed, "SessionClosing", "10:00:01", "{\"sessionId\":" + closed + "}");
            send(
                    "reservation.session",
                    sessionId,
                    "SessionAvailabilityChanged",
                    "10:00:02",
                    "{\"sessionId\":%d,\"soldOut\":true,\"version\":1}".formatted(sessionId));
            Thread.sleep(OUTAGE.toMillis());
        } finally {
            unpause();
        }

        try {
            await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                String key = "q:" + sessionId + ":conf";
                assertThat(redis.opsForHash().get(key, "admissionPerSecond")).isEqualTo("80");
                assertThat(redis.opsForHash().get(key, "soldOut")).isEqualTo("1");
                assertThat(redis.opsForHash().get("q:" + closed + ":conf", "status"))
                        .isEqualTo("CLOSING");
            });
            assertThat(dltKeys("event.session.queue.DLT", "reservation.session.queue.DLT"))
                    .doesNotContain(String.valueOf(sessionId), String.valueOf(closed));
        } finally {
            redis.delete(redis.keys("q:" + closed + ":*"));
            redis.opsForSet().remove("q:open", String.valueOf(closed));
        }
    }

    private void pause() {
        container
                .getDockerClient()
                .pauseContainerCmd(container.getContainerId())
                .exec();
    }

    private void unpause() {
        container
                .getDockerClient()
                .unpauseContainerCmd(container.getContainerId())
                .exec();
    }

    private void send(String topic, long sid, String type, String time, String payload) {
        kafka.send(topic, String.valueOf(sid), """
                {"eventId":"%s","eventType":"%s","occurredAt":"2026-11-15T%s.000+09:00","aggregateId":"%d","payload":%s}""".formatted(UUID.randomUUID(), type, time, sid, payload));
    }

    private static String conf(long sid, int admission) {
        return """
                {"sessionId":%d,"saleOpenAt":"2026-12-01T20:00:00+09:00",\
                "admissionPerSecond":%d,"maxActiveUsers":300}""".formatted(sid, admission);
    }

    private List<String> dltKeys(String... topics) {
        List<String> keys = new ArrayList<>();
        try (Consumer<Object, Object> consumer = consumers.createConsumer("dlt-check-" + UUID.randomUUID(), "")) {
            List<TopicPartition> partitions = Set.of(topics).stream()
                    .flatMap(topic -> consumer.partitionsFor(topic).stream())
                    .map(p -> new TopicPartition(p.topic(), p.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var ends = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
                for (ConsumerRecord<Object, Object> record : consumer.poll(Duration.ofMillis(200))) {
                    keys.add(String.valueOf(record.key()));
                }
            }
        }
        return keys;
    }
}
