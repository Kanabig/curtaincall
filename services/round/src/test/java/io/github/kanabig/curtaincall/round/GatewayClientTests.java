package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import java.net.http.HttpClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class GatewayClientTests {

    private GatewayClient client(String url) {
        RoundProperties properties = new RoundProperties(
                url,
                "",
                "",
                true,
                new RoundProperties.Rules(4, null, null, null, null),
                null,
                null,
                null,
                new RoundProperties.Bot(
                        0.2,
                        30,
                        8,
                        java.time.Duration.ofMillis(600),
                        0.7,
                        java.time.Duration.ofMillis(100),
                        java.time.Duration.ofSeconds(4),
                        0.15,
                        java.time.Duration.ofSeconds(6),
                        0.3,
                        "tok_approve",
                        16,
                        java.time.Duration.ofMinutes(5)),
                null,
                new RoundProperties.Result(
                        "http://reservation:8084", "http://queue:8083", null, 100, null, null, null));
        return new GatewayClient(HttpClient.newHttpClient(), new ObjectMapper(), properties);
    }

    @Test
    @DisplayName("429를 받으면 Retry-After만큼 기다렸다가 다시 보내고, 기다린 횟수를 알려 준다")
    void retriesAfterThrottle() throws Exception {
        try (FakeGateway gateway = new FakeGateway(1)) {
            gateway.throttleLogins.set(2);
            ApiResponse response = client(gateway.url()).login(FakeGateway.ADMIN_EMAIL, FakeGateway.ADMIN_PASSWORD);
            assertThat(response.ok()).isTrue();
            assertThat(response.throttled()).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("연결할 수 없으면 예외 대신 IO_ERROR 응답을 돌려준다")
    void connectionFailure() {
        ApiResponse response = client("http://127.0.0.1:1").seatMap(1);
        assertThat(response.ioError()).isTrue();
        assertThat(response.is("IO_ERROR")).isTrue();
    }
}
