package io.github.kanabig.curtaincall.queue.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.github.kanabig.curtaincall.queue.QueueIntegrationTest;
import io.lettuce.core.RedisLoadingException;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** 실제로 던져지는 예외로 무한 재시도 대상을 가른다. 명령 타임아웃은 RedisOutageConsumeTests가 컨테이너를 멈춰 확인한다. */
class RedisFailureClassificationTests extends QueueIntegrationTest {

    @Test
    @DisplayName("연결할 수 없으면 복구까지 재시도한다")
    void connectionFailure() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        LettuceConnectionFactory factory = new LettuceConnectionFactory("localhost", closedPort);
        factory.afterPropertiesSet();
        factory.start();
        try {
            Throwable error = catchThrowable(
                    () -> new StringRedisTemplate(factory).opsForValue().get("k"));

            assertThat(KafkaErrorHandlingConfig.redisUnavailable(error)).isTrue();
        } finally {
            factory.destroy();
        }
    }

    @Test
    @DisplayName("Redis가 데이터를 적재하는 중이면 복구까지 재시도한다")
    void loading() {
        Throwable error = new RedisSystemException(
                "Error in execution", new RedisLoadingException("LOADING Redis is loading the dataset in memory"));

        assertThat(KafkaErrorHandlingConfig.redisUnavailable(error)).isTrue();
    }

    @Test
    @DisplayName("스크립트 오류와 타입 오류는 기다려도 낫지 않으므로 유한 재시도 대상이다")
    void commandErrors() {
        String key = "q:" + sessionId + ":wrongtype";
        redis.opsForValue().set(key, "text");

        Throwable scriptError = catchThrowable(() ->
                redis.execute(new DefaultRedisScript<>("return redis.call('NOSUCHCOMMAND')", Long.class), List.of()));
        Throwable wrongType = catchThrowable(() -> redis.opsForHash().get(key, "f"));

        assertThat(scriptError).isNotNull();
        assertThat(wrongType).isNotNull();
        assertThat(KafkaErrorHandlingConfig.redisUnavailable(scriptError)).isFalse();
        assertThat(KafkaErrorHandlingConfig.redisUnavailable(wrongType)).isFalse();
    }
}
