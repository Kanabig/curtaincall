package io.github.kanabig.curtaincall.round;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** reservation·queue의 내부 조회 API를 흉내 내는 테스트 서버. 회차별로 응답 본문을 정해 둔다. 정하지 않은 회차는 빈 기록이다. */
class FakeInternals implements AutoCloseable {

    private final HttpServer server;
    private final Map<Long, String> reservation = new ConcurrentHashMap<>();
    private final Map<Long, String> queue = new ConcurrentHashMap<>();
    final AtomicInteger calls = new AtomicInteger();
    /** 켜 두면 모든 조회가 503이다. */
    volatile boolean failing;

    /** 이 회차의 조회는 {@link #release()}를 부를 때까지 응답하지 않는다. */
    volatile long hangingSession = -1;

    private volatile CountDownLatch hang = new CountDownLatch(1);
    final CountDownLatch hanging = new CountDownLatch(1);

    void release() {
        hangingSession = -1;
        hang.countDown();
        hang = new CountDownLatch(1);
    }

    FakeInternals() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/internal/sessions/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reservation(long sessionId, String json) {
        reservation.put(sessionId, json);
    }

    void queue(long sessionId, String json) {
        queue.put(sessionId, json);
    }

    private void handle(HttpExchange ex) throws IOException {
        calls.incrementAndGet();
        String[] parts = ex.getRequestURI().getPath().split("/");
        // /internal/sessions/{id}/{kind}
        long sessionId = Long.parseLong(parts[3]);
        String kind = parts[4];
        if (sessionId == hangingSession) {
            CountDownLatch latch = hang;
            hanging.countDown();
            try {
                latch.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        String body;
        int status = 200;
        if (failing) {
            status = 503;
            body = "{}";
        } else if ("result-records".equals(kind)) {
            body = reservation.getOrDefault(sessionId, "{\"sessionId\":" + sessionId + ",\"holds\":[],\"orders\":[]}");
        } else {
            body = queue.getOrDefault(sessionId, "[]");
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
