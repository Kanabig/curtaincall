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

@Configuration
@EnableScheduling
@EnableConfigurationProperties({RoundProperties.class, CleanupProperties.class, ScaleProperties.class})
public class RoundConfig {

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
