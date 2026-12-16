package io.github.kanabig.curtaincall.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.core.io.FileSystemResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/** [GW-3] 하위 서비스와의 keep-alive 연결이 닫히는 경우. */
@AutoConfigureWebTestClient
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "curtaincall.jwt.access-secret=test-access-secret-0123456789abcdef-test",
            "curtaincall.jwt.entry-secret=test-entry-secret-0123456789abcdef-test",
            "management.server.port=0",
            "spring.cloud.gateway.server.webflux.httpclient.pool.max-idle-time=200ms"
        })
class UpstreamConnectionTests {

    static final AtomicInteger CONNECTIONS = new AtomicInteger();
    static final AtomicBoolean DROP_REUSED = new AtomicBoolean();
    static final ServerSocket SERVER = start();

    static ServerSocket start() {
        try {
            ServerSocket server = new ServerSocket(0);
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket socket = server.accept();
                        CONNECTIONS.incrementAndGet();
                        Thread.ofVirtual().start(() -> serve(socket));
                    } catch (IOException e) {
                        return;
                    }
                }
            });
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 200을 돌려주고 연결을 유지한다. DROP_REUSED면 재사용한 연결의 요청은 읽기만 하고 응답 없이 닫는다. */
    private static void serve(Socket socket) {
        try (socket) {
            BufferedReader in =
                    new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            for (int served = 0; ; served++) {
                String line = in.readLine();
                while (line != null && !line.isEmpty()) {
                    line = in.readLine();
                }
                if (line == null || served > 0 && DROP_REUSED.get()) {
                    return;
                }
                socket.getOutputStream()
                        .write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                socket.getOutputStream().flush();
            }
        } catch (IOException ignored) {
            // gateway가 연결을 닫으면 끝낸다
        }
    }

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        registry.add("QUEUE_SERVICE_URL", () -> "http://localhost:" + SERVER.getLocalPort());
    }

    @AfterAll
    static void stop() throws IOException {
        SERVER.close();
    }

    @Autowired
    WebTestClient client;

    @Value("${spring.cloud.gateway.server.webflux.httpclient.pool.max-idle-time}")
    Duration testMaxIdleTime;

    @BeforeEach
    void expireIdleConnections() throws InterruptedException {
        Thread.sleep(testMaxIdleTime.multipliedBy(2));
        DROP_REUSED.set(false);
    }

    @Test
    @DisplayName("재사용한 연결이 응답 전에 닫히면 503 Problem Details")
    void closedBeforeResponse() {
        DROP_REUSED.set(true);
        enter().expectStatus().isOk();
        enter().expectStatus().isEqualTo(503).expectBody().jsonPath("$.code").isEqualTo("UPSTREAM_UNAVAILABLE");
    }

    @Test
    @DisplayName("max-idle-time이 지난 연결은 다시 쓰지 않는다")
    void idleConnectionEvicted() throws InterruptedException {
        DROP_REUSED.set(true);
        enter().expectStatus().isOk();
        int before = CONNECTIONS.get();
        Thread.sleep(testMaxIdleTime.multipliedBy(2));
        enter().expectStatus().isOk();
        assertThat(CONNECTIONS.get()).isEqualTo(before + 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"user", "event", "queue", "reservation", "round"})
    @DisplayName("gateway의 max-idle-time은 하위 서비스의 keep-alive보다 짧다")
    void idleTimeShorterThanKeepAlive(String service) {
        Duration maxIdle = duration("gateway", "spring.cloud.gateway.server.webflux.httpclient.pool.max-idle-time");
        assertThat(maxIdle).isLessThan(duration(service, "server.tomcat.keep-alive-timeout"));
    }

    private static Duration duration(String service, String key) {
        Path file = Path.of("..", service, "src/main/resources/application.yml");
        assertThat(Files.exists(file)).isTrue();
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(file));
        String value = yaml.getObject().getProperty(key);
        assertThat(value).as("%s %s", service, key).isNotNull();
        return DurationStyle.detectAndParse(value);
    }

    private WebTestClient.ResponseSpec enter() {
        String token = GatewayAuthTests.token(
                "1", "USER", Instant.now(), Instant.now().plusSeconds(600), "test-access-secret-0123456789abcdef-test");
        return client.post()
                .uri("/api/v1/queue/sessions/8/entries")
                .headers(h -> h.setBearerAuth(token))
                .exchange();
    }
}
