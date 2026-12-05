package io.github.kanabig.curtaincall.round.client;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 결과 집계용 내부 조회 클라이언트. round가 gateway 밖의 서비스 주소를 부르는 유일한 곳이고, 읽기 전용 두 경로({@code /internal/sessions/{id}/result-records},
 * {@code /internal/sessions/{id}/queue-entries})만 쓴다. 예매 경로에서는 부르지 않는다.
 */
@Component
public class ResultRecordsClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final String reservationUrl;
    private final String queueUrl;

    public ResultRecordsClient(HttpClient http, ObjectMapper mapper, RoundProperties properties) {
        this.http = http;
        this.mapper = mapper;
        this.reservationUrl = trim(properties.result().reservationUrl());
        this.queueUrl = trim(properties.result().queueUrl());
    }

    /** 사용자별 점유 집계와 주문별 상태 이력. */
    public ReservationRecords reservationRecords(long sessionId) {
        JsonNode body = get(reservationUrl + "/internal/sessions/" + sessionId + "/result-records");
        List<Hold> holds = new ArrayList<>();
        body.path("holds")
                .forEach(h -> holds.add(new Hold(
                        h.path("userId").asLong(),
                        h.path("attempts").asInt(),
                        h.path("successes").asInt(),
                        h.path("conflicts").asInt(),
                        instant(h.path("firstAttemptAt")),
                        instant(h.path("firstSuccessAt")))));
        List<OrderRecord> orders = new ArrayList<>();
        body.path("orders").forEach(o -> {
            List<Transition> history = new ArrayList<>();
            o.path("history")
                    .forEach(t -> history.add(new Transition(t.path("status").asString(), instant(t.path("at")))));
            orders.add(new OrderRecord(
                    o.path("orderId").asString(), o.path("userId").asLong(), history));
        });
        return new ReservationRecords(holds, orders);
    }

    /** 대기열 진입 순번과 입장 시각. */
    public List<QueueEntry> queueEntries(long sessionId) {
        JsonNode body = get(queueUrl + "/internal/sessions/" + sessionId + "/queue-entries");
        List<QueueEntry> entries = new ArrayList<>();
        body.forEach(e -> entries.add(new QueueEntry(
                e.path("userId").asLong(),
                millis(e.path("enteredAtMs")),
                e.path("initialPosition").isNumber() ? e.path("initialPosition").asLong() : null,
                millis(e.path("admittedAtMs")))));
        return entries;
    }

    private JsonNode get(String url) {
        try {
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(URI.create(url))
                            .timeout(TIMEOUT)
                            .header("Accept", "application/json")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("조회 실패 " + url + " status=" + response.statusCode());
            }
            return mapper.readTree(response.body());
        } catch (IOException e) {
            throw new IllegalStateException("조회 실패 " + url + " " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("조회 중단 " + url, e);
        }
    }

    private static Instant instant(JsonNode node) {
        return node.isString() ? Instant.parse(node.asString()) : null;
    }

    private static Instant millis(JsonNode node) {
        return node.isNumber() ? Instant.ofEpochMilli(node.asLong()) : null;
    }

    private static String trim(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    public record ReservationRecords(List<Hold> holds, List<OrderRecord> orders) {}

    public record Hold(
            long userId, int attempts, int successes, int conflicts, Instant firstAttemptAt, Instant firstSuccessAt) {}

    public record OrderRecord(String orderId, long userId, List<Transition> history) {}

    public record Transition(String status, Instant at) {}

    public record QueueEntry(long userId, Instant enteredAt, Long initialPosition, Instant admittedAt) {}
}
