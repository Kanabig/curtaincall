package io.github.kanabig.curtaincall.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.redis.testcontainers.RedisContainer;
import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import io.github.kanabig.curtaincall.user.repository.UserRepository;
import io.github.kanabig.curtaincall.user.service.UserService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/** [USR-2, USR-3, USR-5] Redis·DB 장애 때의 응답과 재발급 토큰 보존. */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestContainersConfig.class)
class AuthFailureTests {

    @Autowired
    TestRestTemplate rest;

    @Autowired
    RedisContainer redisContainer;

    @MockitoSpyBean
    UserRepository repository;

    @MockitoSpyBean
    UserService userService;

    @Test
    @DisplayName("Redis에 접근할 수 없으면 로그인·게스트 입장·재발급은 503 AUTH_UNAVAILABLE")
    void redisUnavailable() {
        String email = UUID.randomUUID() + "@curtaincall.test";
        rest.postForEntity(
                "/api/v1/users", Map.of("email", email, "password", "S3cret-pass-word", "name", "a"), JsonNode.class);
        String refreshToken = guestRefreshToken();

        redisContainer
                .getDockerClient()
                .pauseContainerCmd(redisContainer.getContainerId())
                .exec();
        try {
            assertUnavailable(post("/api/v1/auth/login", Map.of("email", email, "password", "S3cret-pass-word")));
            assertUnavailable(post("/api/v1/auth/guest", Map.of("nickname", "게스트")));
            assertUnavailable(post("/api/v1/auth/refresh", Map.of("refreshToken", refreshToken)));
        } finally {
            redisContainer
                    .getDockerClient()
                    .unpauseContainerCmd(redisContainer.getContainerId())
                    .exec();
        }
    }

    @Test
    @DisplayName("[USR-3] 재발급 중 사용자 조회가 실패하면 기존 refresh token을 다시 쓸 수 있다")
    void lookupFailureKeepsToken() {
        String refreshToken = guestRefreshToken();
        doThrow(new DataAccessResourceFailureException("db down"))
                .when(repository)
                .findById(anyLong());

        ResponseEntity<JsonNode> failed = post("/api/v1/auth/refresh", Map.of("refreshToken", refreshToken));
        reset(repository);

        assertThat(failed.getStatusCode().is5xxServerError()).isTrue();
        assertThat(post("/api/v1/auth/refresh", Map.of("refreshToken", refreshToken))
                        .getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("[USR-5] 게스트 활동 시각 갱신이 실패해도 재발급은 성공한다")
    void touchFailureDoesNotBlockRefresh() {
        String refreshToken = guestRefreshToken();
        doThrow(new DataAccessResourceFailureException("db down"))
                .when(userService)
                .touchGuest(anyLong());

        ResponseEntity<JsonNode> response = post("/api/v1/auth/refresh", Map.of("refreshToken", refreshToken));
        reset(userService);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("refreshToken").asText()).isNotEqualTo(refreshToken);
    }

    private String guestRefreshToken() {
        return post("/api/v1/auth/guest", Map.of("nickname", "게스트"))
                .getBody()
                .get("refreshToken")
                .asText();
    }

    private ResponseEntity<JsonNode> post(String path, Map<String, String> body) {
        return rest.postForEntity(path, body, JsonNode.class);
    }

    private static void assertUnavailable(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().get("code").asText()).isEqualTo("AUTH_UNAVAILABLE");
    }
}
