package io.github.kanabig.curtaincall.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.redis.testcontainers.RedisContainer;
import io.github.kanabig.curtaincall.gateway.config.RateLimitProperties.Bucket;
import io.github.kanabig.curtaincall.gateway.filter.TokenBucketLimiter;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Hooks;

/** [GW-2] Redis가 느릴 때 Reactor 타임아웃이 Lettuce 명령 타임아웃보다 먼저 끝나, 늦게 도착한 오류가 버려지지(onErrorDropped) 않는다. */
@SpringBootTest(
        properties = {
            "curtaincall.jwt.access-secret=test-access-secret-0123456789abcdef-test",
            "curtaincall.jwt.entry-secret=test-entry-secret-0123456789abcdef-test",
            "management.server.port=0",
            "curtaincall.rate-limit.circuit-open=100ms"
        })
class RedisTimeoutOrderTests {

    static final RedisContainer REDIS = new RedisContainer("redis:8.0.6");

    static {
        REDIS.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getRedisHost);
        registry.add("spring.data.redis.port", REDIS::getRedisPort);
        // src/test/resources가 타임아웃을 넓혀 두므로 배포 설정의 값을 읽어 덮어쓴다
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        String timeout = yaml.getObject().getProperty("spring.data.redis.timeout");
        registry.add("spring.data.redis.timeout", () -> timeout);
    }

    @Autowired
    TokenBucketLimiter limiter;

    @Test
    @DisplayName("Redis 응답이 밀린 동안 동시 호출이 모두 시간 초과해도 onErrorDropped가 없다")
    void noDroppedErrorsWhenRedisIsSlow() throws IOException, InterruptedException {
        var bucket = new Bucket(1000, 100_000);
        // 첫 연결과 스크립트 적재를 끝낸다
        limiter.acquire("test", "warmup", bucket).block(Duration.ofSeconds(5));
        List<Throwable> dropped = new CopyOnWriteArrayList<>();
        Hooks.onErrorDropped(dropped::add);
        try {
            for (int round = 0; round < 20; round++) {
                REDIS.execInContainer("redis-cli", "CLIENT", "PAUSE", "1000", "ALL");
                // 서킷이 닫혀 있을 때 한꺼번에 구독해 모두 Redis를 부른다
                Flux.range(0, 5000)
                        .flatMap(i -> limiter.acquire("test", "user-" + i, bucket), 5000)
                        .blockLast(Duration.ofSeconds(10));
                // 정지가 풀린 뒤 프로브 하나로 서킷을 닫는다
                Thread.sleep(1500);
                limiter.acquire("test", "probe", bucket).block(Duration.ofSeconds(5));
                Thread.sleep(300);
            }
        } finally {
            Hooks.resetOnErrorDropped();
        }
        assertThat(dropped).isEmpty();
    }
}
