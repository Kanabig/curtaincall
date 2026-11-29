package io.github.kanabig.curtaincall.notification;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** event의 /internal/sessions/{id}/ticket-info. {@code fail}이면 500. */
final class FakeEvent {

    private final HttpServer server;
    final List<String> requests = new CopyOnWriteArrayList<>();
    volatile boolean fail;

    FakeEvent() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/internal/sessions/", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            requests.add(exchange.getRequestURI().getPath() + "?" + query);
            boolean seats = query != null && query.contains("seatIds=");
            byte[] body = (fail
                            ? "{}"
                            : "{\"performanceName\":\"햄릿\",\"startAt\":\"2026-12-05T19:00:00+09:00\",\"seats\":["
                                    + (seats
                                            ? "{\"seatId\":901,\"floor\":1,\"section\":\"B\",\"row\":\"3\",\"number\":5},"
                                                    + "{\"seatId\":902,\"floor\":1,\"section\":\"B\",\"row\":\"3\",\"number\":6}"
                                            : "")
                                    + "]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(fail ? 500 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reset() {
        fail = false;
        requests.clear();
    }
}
