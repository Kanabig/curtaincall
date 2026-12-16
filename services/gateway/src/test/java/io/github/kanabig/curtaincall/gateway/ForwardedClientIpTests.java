package io.github.kanabig.curtaincall.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.yaml.snakeyaml.Yaml;

/**
 * [GW-2] compose 배포 구성(nginx → gateway)에서 IP 한도가 클라이언트마다 나뉘는지 본다. 신뢰 설정은 compose.yml의 gateway 값을 그대로 읽어 쓴다.
 */
@AutoConfigureWebTestClient
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "curtaincall.jwt.access-secret=test-access-secret-0123456789abcdef-test",
            "curtaincall.jwt.entry-secret=test-entry-secret-0123456789abcdef-test",
            "management.server.port=0",
            "curtaincall.rate-limit.ip-guest.rate-per-second=0.1",
            "curtaincall.rate-limit.ip-guest.burst=3"
        })
class ForwardedClientIpTests {

    static final StubBackend STUB = new StubBackend();
    static final RedisContainer REDIS = new RedisContainer("redis:8.0.6");

    static {
        REDIS.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        STUB.routeAllServicesHere(registry);
        registry.add("spring.data.redis.host", REDIS::getRedisHost);
        registry.add("spring.data.redis.port", REDIS::getRedisPort);
        registry.add("RATE_LIMIT_TRUST_FORWARDED_FOR", ForwardedClientIpTests::composeTrustForwardedFor);
    }

    @AfterAll
    static void stopStub() {
        STUB.server.stop(0);
    }

    @Autowired
    WebTestClient client;

    @Autowired
    ReactiveStringRedisTemplate redis;

    @BeforeEach
    void reset() {
        redis.keys("gateway:rl:*").flatMap(redis::delete).blockLast();
    }

    @Test
    @DisplayName("[USR-5] 게스트 발급 한도는 클라이언트 IP마다 따로 세고 넘으면 429다")
    void guestLimitPerClientIp() {
        for (int i = 0; i < 3; i++) {
            issueGuest("203.0.113.5").expectStatus().isOk();
        }
        issueGuest("203.0.113.5").expectStatus().isEqualTo(429).expectHeader().exists(HttpHeaders.RETRY_AFTER);
        issueGuest("203.0.113.6").expectStatus().isOk();
    }

    @Test
    @DisplayName("X-Forwarded-For 앞쪽 값을 바꿔도 한도를 우회하지 못한다")
    void forgedValuesDoNotBypass() {
        for (int i = 0; i < 3; i++) {
            issueGuest("198.51.100." + i + ", 203.0.113.5").expectStatus().isOk();
        }
        issueGuest("198.51.100.9, 203.0.113.5").expectStatus().isEqualTo(429);
    }

    @Test
    @DisplayName("nginx는 클라이언트가 보낸 X-Forwarded-For를 연결 주소로 덮어쓴다")
    void nginxOverwritesForwardedFor() throws IOException {
        assertThat(Files.readString(Path.of("../../frontend/nginx.conf")))
                .contains("proxy_set_header X-Forwarded-For $remote_addr;")
                .doesNotContain("$proxy_add_x_forwarded_for");
    }

    private WebTestClient.ResponseSpec issueGuest(String forwardedFor) {
        return client.post()
                .uri("/api/v1/auth/guest")
                .header("X-Forwarded-For", forwardedFor)
                .exchange();
    }

    /** compose.yml의 gateway가 넣는 값. 환경변수를 주지 않았을 때의 기본값이고, 항목이 없으면 컨테이너처럼 false다. */
    private static String composeTrustForwardedFor() {
        try {
            Map<String, Map<String, Map<String, Map<String, Object>>>> compose =
                    new Yaml().load(Files.readString(Path.of("../../compose.yml")));
            Object value =
                    compose.get("services").get("gateway").get("environment").get("RATE_LIMIT_TRUST_FORWARDED_FOR");
            if (value == null) {
                return "false";
            }
            Matcher substitution = Pattern.compile("\\$\\{\\w+:-(.*)}").matcher(value.toString());
            return substitution.matches() ? substitution.group(1) : value.toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
