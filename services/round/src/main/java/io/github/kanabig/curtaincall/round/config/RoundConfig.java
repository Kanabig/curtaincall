package io.github.kanabig.curtaincall.round.config;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableScheduling
@EnableConfigurationProperties({RoundProperties.class, CleanupProperties.class, ScaleProperties.class})
public class RoundConfig {

    /** 정리 잡 전용 스케줄러 이름. */
    public static final String CLEANUP_SCHEDULER = "roundCleanupScheduler";

    /** 결과 재집계 전용 스케줄러 이름. */
    public static final String RECOLLECT_SCHEDULER = "roundRecollectScheduler";

    /**
     * 라운드 tick용. Boot 기본 스케줄러는 스레드 1개를 모든 {@code @Scheduled}가 나눠 쓰는데, 정리 잡이 gateway를 동기 호출(최대 10초)하는 동안 tick이 밀려 오픈 전이가 늦는다. 이 이름의 빈이 있어야
     * 기본 {@code @Scheduled}가 정리 스케줄러가 아니라 이쪽으로 간다. tick 하나뿐이라 풀 크기는 1이다.
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        return scheduler("round-tick-");
    }

    /** 정리 잡 전용. 종료 시점 실행과 안전망 실행이 같은 스레드에서 차례로 돌아 같은 회차를 동시에 지우지 않는다. */
    @Bean(CLEANUP_SCHEDULER)
    ThreadPoolTaskScheduler roundCleanupScheduler() {
        return scheduler("round-cleanup-");
    }

    /** 재집계는 내부 조회를 동기 호출하므로 tick과 스레드를 나누지 않는다. */
    @Bean(RECOLLECT_SCHEDULER)
    ThreadPoolTaskScheduler roundRecollectScheduler() {
        return scheduler("round-recollect-");
    }

    private static ThreadPoolTaskScheduler scheduler(String prefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        return scheduler;
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** 봇 수백 명이 한 연결 풀을 같이 쓴다. 요청마다 가상 스레드에서 돈다. */
    @Bean(destroyMethod = "close")
    java.util.concurrent.ExecutorService botExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    HttpClient gatewayHttpClient(java.util.concurrent.ExecutorService botExecutor) {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .executor(botExecutor)
                .build();
    }
}
