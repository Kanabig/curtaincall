package io.github.kanabig.curtaincall.round.client;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * gateway의 공개 경로만 부르는 클라이언트. 일반 사용자와 같은 길이라 서비스 포트나 내부 경로는 알지 못한다. 429를 받으면 {@code Retry-After}만큼 기다렸다가 다시
 * 보낸다.
 */
@Component
public class GatewayClient {

    private static final Logger log = LoggerFactory.getLogger(GatewayClient.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_THROTTLE_RETRIES = 12;
    private static final long MAX_RETRY_AFTER_MILLIS = 5_000;

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final String baseUrl;

    public GatewayClient(HttpClient http, ObjectMapper mapper, RoundProperties properties) {
        this.http = http;
        this.mapper = mapper;
        String url = properties.gatewayUrl();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    // ---- user
    public ApiResponse signUp(String email, String password, String name) {
        return send("POST", "/api/v1/users", null, null, Map.of("email", email, "password", password, "name", name));
    }

    public ApiResponse login(String email, String password) {
        return send("POST", "/api/v1/auth/login", null, null, Map.of("email", email, "password", password));
    }

    // ---- event (관리자)
    public ApiResponse performance(long performanceId) {
        return send("GET", "/api/v1/performances/" + performanceId, null, null, null);
    }

    public ApiResponse createSession(
            String adminToken, long performanceId, String idempotencyKey, Map<String, Object> body) {
        return send(
                "POST",
                "/api/v1/admin/performances/" + performanceId + "/sessions",
                adminToken,
                Map.of("Idempotency-Key", idempotencyKey),
                body);
    }

    public ApiResponse findSession(String adminToken, String idempotencyKey) {
        return send("GET", "/api/v1/admin/sessions?clientKey=" + idempotencyKey, adminToken, null, null);
    }

    public ApiResponse closeSession(String adminToken, long sessionId) {
        return send("POST", "/api/v1/admin/sessions/" + sessionId + "/close", adminToken, null, null);
    }

    public ApiResponse deleteSession(String adminToken, long sessionId) {
        return send("DELETE", "/api/v1/admin/sessions/" + sessionId, adminToken, null, null);
    }

    public ApiResponse seatMap(long sessionId) {
        return send("GET", "/api/v1/sessions/" + sessionId + "/seat-map", null, null, null);
    }

    // ---- queue
    public ApiResponse enterQueue(String token, long sessionId) {
        return send("POST", "/api/v1/queue/sessions/" + sessionId + "/entries", token, null, null);
    }

    public ApiResponse queueStatus(String token, long sessionId) {
        return send("GET", "/api/v1/queue/sessions/" + sessionId + "/entries/me", token, null, null);
    }

    public ApiResponse leaveQueue(String token, long sessionId) {
        return send("DELETE", "/api/v1/queue/sessions/" + sessionId + "/entries/me", token, null, null);
    }

    // ---- reservation
    public ApiResponse seatStatus(String token, long sessionId) {
        return send("GET", "/api/v1/sessions/" + sessionId + "/seat-status", token, null, null);
    }

    public ApiResponse hold(String token, String entryToken, long sessionId, java.util.List<Long> seatIds) {
        return send(
                "POST",
                "/api/v1/sessions/" + sessionId + "/holds",
                token,
                Map.of("X-Entry-Token", entryToken),
                Map.of("seatIds", seatIds));
    }

    public ApiResponse releaseHold(String token, String holdId) {
        return send("DELETE", "/api/v1/holds/" + holdId, token, null, null);
    }

    public ApiResponse createOrder(String token, String entryToken, String holdId) {
        return send(
                "POST",
                "/api/v1/orders",
                token,
                Map.of(
                        "X-Entry-Token",
                        entryToken,
                        "Idempotency-Key",
                        UUID.randomUUID().toString()),
                Map.of("holdId", holdId));
    }

    public ApiResponse startPayment(String token, String entryToken, String orderId, String cardToken) {
        return send(
                "POST",
                "/api/v1/orders/" + orderId + "/payment",
                token,
                Map.of(
                        "X-Entry-Token",
                        entryToken,
                        "Idempotency-Key",
                        UUID.randomUUID().toString()),
                Map.of("method", "CARD", "cardToken", cardToken));
    }

    public ApiResponse order(String token, String orderId) {
        return send("GET", "/api/v1/orders/" + orderId, token, null, null);
    }

    public ApiResponse confirmedReservations(String token) {
        return send("GET", "/api/v1/reservations?status=CONFIRMED&size=50", token, null, null);
    }

    public ApiResponse reservation(String token, String reservationId) {
        return send("GET", "/api/v1/reservations/" + reservationId, token, null, null);
    }

    public ApiResponse cancelReservation(String token, String reservationId) {
        return send(
                "POST",
                "/api/v1/reservations/" + reservationId + "/cancel",
                token,
                Map.of("Idempotency-Key", UUID.randomUUID().toString()),
                null);
    }

    ApiResponse send(String method, String path, String token, Map<String, String> headers, Object body) {
        int throttled = 0;
        while (true) {
            ApiResponse response = sendOnce(method, path, token, headers, body, throttled);
            if (response.status() != 429 || throttled >= MAX_THROTTLE_RETRIES) {
                return response;
            }
            throttled++;
            if (!pause(retryAfterMillis(response))) {
                return new ApiResponse(0, "INTERRUPTED", null, throttled);
            }
        }
    }

    private ApiResponse sendOnce(
            String method, String path, String token, Map<String, String> headers, Object body, int throttled) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/json");
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            if (headers != null) {
                headers.forEach(request::header);
            }
            if (body != null) {
                request.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
            } else {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode json = parse(response.body());
            String code =
                    json != null && json.hasNonNull("code") ? json.get("code").asString() : null;
            long retryAfter = response.headers().firstValueAsLong("Retry-After").orElse(1);
            return new ApiResponse(
                    response.statusCode(), code, withRetryAfter(json, response.statusCode(), retryAfter), throttled);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ApiResponse(0, "INTERRUPTED", null, throttled);
        } catch (IOException | RuntimeException e) {
            log.debug("{} {} 실패: {}", method, path, e.toString());
            return new ApiResponse(0, "IO_ERROR", null, throttled);
        }
    }

    private JsonNode parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(text);
        } catch (JacksonException e) {
            return null;
        }
    }

    /** 429는 본문이 없을 수 있어 대기 시간을 응답에 실어 나른다. */
    private JsonNode withRetryAfter(JsonNode json, int status, long retryAfterSeconds) {
        if (status != 429) {
            return json;
        }
        return mapper.createObjectNode().put("retryAfterSeconds", retryAfterSeconds);
    }

    private static long retryAfterMillis(ApiResponse response) {
        long seconds = response.body() == null
                ? 1
                : response.body().path("retryAfterSeconds").asLong(1);
        long millis = Math.min(Math.max(seconds, 1) * 1000, MAX_RETRY_AFTER_MILLIS);
        return millis + ThreadLocalRandom.current().nextLong(0, 400);
    }

    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
