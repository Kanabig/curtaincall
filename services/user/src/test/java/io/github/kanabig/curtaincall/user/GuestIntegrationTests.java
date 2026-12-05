package io.github.kanabig.curtaincall.user;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.testsupport.TestContainersConfig;
import io.github.kanabig.curtaincall.user.service.GuestCleanup;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/** [USR-5] 게스트 입장, 재발급·로그아웃, 비활성 정리. */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestContainersConfig.class)
class GuestIntegrationTests {

    @Autowired
    TestRestTemplate rest;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    GuestCleanup cleanup;

    @Value("${curtaincall.jwt.access-secret}")
    String secret;

    @Test
    @DisplayName("[USR-5] 닉네임만으로 GUEST 토큰을 받고 이메일·비밀번호 해시는 비어 있다")
    void guestIssuesTokens() {
        ResponseEntity<JsonNode> response = guest("연습생");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body.get("refreshToken").asString()).isNotBlank();
        assertThat(body.get("expiresIn").asLong()).isEqualTo(1800);
        Jwt jwt = decoder().decode(body.get("accessToken").asString());
        assertThat(jwt.getClaimAsString("role")).isEqualTo("GUEST");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT email, password_hash, name, last_active_at FROM users WHERE user_id = ?",
                Long.valueOf(jwt.getSubject()));
        assertThat(row.get("email")).isNull();
        assertThat(row.get("password_hash")).isNull();
        assertThat(row.get("name")).isEqualTo("연습생");
        assertThat(row.get("last_active_at")).isNotNull();
    }

    @Test
    @DisplayName("[USR-5] 닉네임이 짧거나 길거나 제어문자·특수문자를 담으면 400")
    void invalidNickname() {
        for (String nickname :
                new String[] {"", "a", "x".repeat(21), "탭\t문자", "줄\n바꿈", "<b>태그</b>", "   ", " ab", "ab ", " a"}) {
            assertThat(guest(nickname).getStatusCode()).as(nickname).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(guest("Guest_01-a.b").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("[USR-5] 게스트도 refresh로 재발급받고 로그아웃하면 그 토큰은 못 쓴다")
    void refreshAndLogout() {
        JsonNode first = guest("재발급").getBody();
        long id = Long.parseLong(
                decoder().decode(first.get("accessToken").asString()).getSubject());
        jdbc.update("UPDATE users SET last_active_at = '2000-01-01 00:00:00' WHERE user_id = ?", id);

        ResponseEntity<JsonNode> refreshed = rest.postForEntity(
                "/api/v1/auth/refresh",
                Map.of("refreshToken", first.get("refreshToken").asString()),
                JsonNode.class);
        assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(decoder()
                        .decode(refreshed.getBody().get("accessToken").asString())
                        .getClaimAsString("role"))
                .isEqualTo("GUEST");
        // 재발급은 마지막 활동으로 친다
        Integer stale = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE user_id = ? AND last_active_at < '2001-01-01'", Integer.class, id);
        assertThat(stale).isZero();

        String second = refreshed.getBody().get("refreshToken").asString();
        assertThat(rest.postForEntity("/api/v1/auth/logout", Map.of("refreshToken", second), Void.class)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(rest.postForEntity("/api/v1/auth/refresh", Map.of("refreshToken", second), JsonNode.class)
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("[USR-5] 게스트는 이메일 로그인 경로로 들어올 수 없다")
    void guestCannotLogin() {
        guest("로그인불가");
        ResponseEntity<JsonNode> login = rest.postForEntity(
                "/api/v1/auth/login", Map.of("email", "", "password", "anything-1234"), JsonNode.class);
        assertThat(login.getStatusCode().is4xxClientError()).isTrue();
    }

    @Test
    @DisplayName("[USR-5] 정리 배치는 기준보다 오래 비활성인 게스트만 지우고 활동 중인 게스트와 일반 회원은 남긴다")
    void cleanupDeletesOnlyInactiveGuests() {
        long stale = idOf(guest("오래된게스트"));
        long staleNoActivity = idOf(guest("활동기록없음"));
        long active = idOf(guest("활동중게스트"));
        long member = memberId();
        jdbc.update(
                "UPDATE users SET last_active_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 15 DAY) WHERE user_id = ?",
                stale);
        jdbc.update(
                "UPDATE users SET last_active_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 15 DAY) WHERE user_id = ?",
                staleNoActivity);
        jdbc.update(
                "UPDATE users SET last_active_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 13 DAY) WHERE user_id = ?",
                active);
        jdbc.update(
                "UPDATE users SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 400 DAY) WHERE user_id = ?", member);

        assertThat(cleanup.run()).isGreaterThanOrEqualTo(2);

        assertThat(exists(stale)).isFalse();
        assertThat(exists(staleNoActivity)).isFalse();
        assertThat(exists(active)).isTrue();
        assertThat(exists(member)).isTrue();
    }

    private long memberId() {
        String email = "member-" + java.util.UUID.randomUUID() + "@example.com";
        rest.postForEntity(
                "/api/v1/users", Map.of("email", email, "password", "S3cret-pass-word", "name", "회원"), String.class);
        return jdbc.queryForObject("SELECT user_id FROM users WHERE email = ?", Long.class, email);
    }

    private boolean exists(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE user_id = ?", Integer.class, id) == 1;
    }

    private long idOf(ResponseEntity<JsonNode> response) {
        return Long.parseLong(decoder()
                .decode(response.getBody().get("accessToken").asString())
                .getSubject());
    }

    private ResponseEntity<JsonNode> guest(String nickname) {
        return rest.postForEntity("/api/v1/auth/guest", Map.of("nickname", nickname), JsonNode.class);
    }

    private NimbusJwtDecoder decoder() {
        return NimbusJwtDecoder.withSecretKey(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
    }
}
