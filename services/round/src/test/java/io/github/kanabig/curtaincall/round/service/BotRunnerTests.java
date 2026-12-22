package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.ObjectMapper;

/** [RND-2] 봇 한 명이 점유를 놓거나 결제에 실패한 뒤 다시 사는지 본다. */
@Timeout(30)
class BotRunnerTests {

    private final AtomicInteger holds = new AtomicInteger();
    private final AtomicInteger releases = new AtomicInteger();
    /** 주문 생성 응답 상태를 순서대로. 비면 201. */
    private final Queue<Integer> orderCreations = new ArrayDeque<>();
    /** 결제 시작 응답 상태를 순서대로. 비면 202. */
    private final Queue<Integer> paymentStarts = new ArrayDeque<>();
    /** 주문 조회 상태를 순서대로. 비면 CONFIRMED. */
    private final Queue<String> orderStates = new ArrayDeque<>();
    /** 이 횟수를 넘는 점유는 입장 만료로 거절한다. */
    private volatile int allowedHolds = 10;

    private HttpServer server;
    private RoundRun run;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    @DisplayName("점유를 놓은 봇은 다시 골라 사고, 포기는 한 번만 한다")
    void rebuysAfterAbandon() {
        play(1.0, 0.0, Clock.systemUTC());

        assertThat(holds.get()).isEqualTo(2);
        assertThat(releases.get()).isEqualTo(1);
        assertThat(run.confirmed.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("결제가 실패하거나 환불되면 다시 산다")
    void rebuysAfterFailedPayment() {
        orderStates.add("FAILED");
        orderStates.add("REFUNDED");

        play(0.0, 0.0, Clock.systemUTC());

        assertThat(holds.get()).isEqualTo(3);
        assertThat(run.failed.get()).isEqualTo(2);
        assertThat(run.confirmed.get()).isEqualTo(1);
        assertThat(run.duplicateSeats()).isZero();
    }

    @Test
    @DisplayName("주문 생성이 실패하면 점유를 풀고 다시 산다")
    void rebuysAfterFailedOrderCreation() {
        orderCreations.add(409);

        play(0.0, 0.0, Clock.systemUTC());

        assertThat(releases.get()).isEqualTo(1);
        assertThat(holds.get()).isEqualTo(2);
        assertThat(run.confirmed.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("결제 시작이 거절되면 점유를 풀고 다시 산다")
    void rebuysAfterRejectedPaymentStart() {
        paymentStarts.add(409);

        play(0.0, 0.0, Clock.systemUTC());

        assertThat(releases.get()).isEqualTo(1);
        assertThat(holds.get()).isEqualTo(2);
        assertThat(run.confirmed.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("결제가 시작됐는지 모르면 점유를 두고 다시 사지 않는다")
    void stopsWhenPaymentStartUnknown() {
        paymentStarts.add(500);

        play(0.0, 0.0, Clock.systemUTC());

        assertThat(holds.get()).isEqualTo(1);
        assertThat(releases.get()).isZero();
    }

    @Test
    @DisplayName("결제 응답 대기 시간이 지난 주문은 다시 사지 않는다")
    void stopsWhenPaymentResultUnknown() {
        orderStates.add("PAYMENT_REQUESTED");

        play(0.0, 0.0, new JumpingClock(Duration.ofSeconds(40)));

        assertThat(holds.get()).isEqualTo(1);
        assertThat(run.confirmed.get()).isZero();
    }

    @Test
    @DisplayName("늦은 결제는 한 번만 한다")
    void paysLateOnlyOnce() {
        orderStates.add("REFUNDED");

        play(0.0, 1.0, Clock.systemUTC());

        assertThat(holds.get()).isEqualTo(2);
        assertThat(run.latePayments.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("입장이 끝나면(403) 다시 사기를 멈춘다")
    void stopsWhenEntryExpired() {
        allowedHolds = 1;
        orderStates.add("FAILED");

        play(0.0, 0.0, Clock.systemUTC());

        assertThat(holds.get()).isEqualTo(2);
        assertThat(run.confirmed.get()).isZero();
        assertThat(run.finished.get()).isEqualTo(1);
    }

    private void play(double abandonRate, double latePayRate, Clock clock) {
        RoundProperties properties = mock(RoundProperties.class);
        Duration millis = Duration.ofMillis(1);
        when(properties.gatewayUrl())
                .thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
        when(properties.rules()).thenReturn(new RoundProperties.Rules(4, millis, millis, millis, millis));
        // 늦은 결제의 대기 시각이 지나 있게 만료 전 여유를 점유 시간보다 길게 둔다
        when(properties.bot())
                .thenReturn(new RoundProperties.Bot(
                        abandonRate,
                        30,
                        1,
                        millis,
                        0.0,
                        millis,
                        millis,
                        latePayRate,
                        Duration.ofMinutes(10),
                        0.0,
                        "tok",
                        16,
                        Duration.ofMinutes(5)));
        BotAccounts accounts = mock(BotAccounts.class);
        when(accounts.tokenFor(1)).thenReturn("token");
        ScaleProperties.Settings settings = new ScaleProperties.Settings(
                "SMALL@1", 1, 30, 200, new ScaleProperties.Phases(millis, millis, millis, millis, millis), Map.of());
        run = new RoundRun(1, 1, Instant.EPOCH, settings);
        run.seats = List.of(new SeatInfo(100, 0));
        run.botLimitFixed = true;
        GatewayClient gateway = new GatewayClient(HttpClient.newHttpClient(), new ObjectMapper(), properties);
        new BotRunner(1, run, gateway, accounts, properties, clock, new Semaphore(1)).run();
    }

    /** 읽을 때마다 {@code step}만큼 흐르는 시계. 결제 대기 시간을 바로 넘긴다. */
    private static final class JumpingClock extends Clock {
        private final Duration step;
        private Instant now = Instant.now();

        JumpingClock(Duration step) {
            this.step = step;
        }

        @Override
        public synchronized Instant instant() {
            now = now.plus(step);
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        ex.getRequestBody().readAllBytes();
        if (method.equals("POST") && path.endsWith("/entries")) {
            send(ex, 200, "{\"status\":\"ADMITTED\",\"entryToken\":\"entry\"}");
        } else if (path.endsWith("/seat-status")) {
            send(ex, 200, "{\"held\":[],\"sold\":[]}");
        } else if (method.equals("POST") && path.endsWith("/holds")) {
            if (holds.incrementAndGet() > allowedHolds) {
                send(ex, 403, "{\"code\":\"ENTRY_TOKEN_INVALID\"}");
            } else {
                send(
                        ex,
                        201,
                        "{\"holdId\":\"h\",\"expiresAt\":\"" + Instant.now().plusSeconds(60) + "\"}");
            }
        } else if (method.equals("DELETE") && path.startsWith("/api/v1/holds/")) {
            releases.incrementAndGet();
            send(ex, 200, "{}");
        } else if (method.equals("POST") && path.equals("/api/v1/orders")) {
            Integer status = orderCreations.poll();
            send(ex, status == null ? 201 : status, "{\"orderId\":\"o\"}");
        } else if (path.endsWith("/payment")) {
            Integer status = paymentStarts.poll();
            send(ex, status == null ? 202 : status, "{}");
        } else if (path.startsWith("/api/v1/orders/")) {
            String state = orderStates.poll();
            send(ex, 200, "{\"status\":\"" + (state == null ? "CONFIRMED" : state) + "\",\"seatIds\":[100]}");
        } else {
            send(ex, 204, "");
        }
    }

    private void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
