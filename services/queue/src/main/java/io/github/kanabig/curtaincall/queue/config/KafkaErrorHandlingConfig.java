package io.github.kanabig.curtaincall.queue.config;

import io.github.kanabig.curtaincall.queue.messaging.InvalidSessionEventException;
import io.lettuce.core.RedisLoadingException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Redis에 접근할 수 없으면(연결 실패, 타임아웃, 기동 중 적재) DLT로 보내지 않고 1s부터 5s까지 늘어나는 간격으로 복구될 때까지 재시도한다. 파티션이 그 레코드에서 멈추므로
 * 순서가 유지되고, 간격이 max.poll.interval.ms보다 훨씬 짧아 컨슈머는 그룹에 남는다. 그 밖의 일시 오류는 1s, 2s, 4s 백오프로 3회 재시도한 뒤 DLT로 보내고, 읽을 수 없는
 * 이벤트는 재시도 없이 바로 보낸다.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaErrorHandlingConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandlingConfig.class);

    /** Redis 장애가 이어지는 동안 이 횟수마다 한 번(5s 간격이면 약 1분) 로그를 남긴다. */
    private static final int LOG_EVERY_ATTEMPTS = 12;

    @Bean
    DefaultErrorHandler sessionErrorHandler(KafkaOperations<Object, Object> template, DltProperties dlt) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                template, (record, e) -> new TopicPartition(dlt.dltTopic(record.topic()), -1));
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1000);
        backOff.setMultiplier(2.0);
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.setCommitRecovered(true);
        handler.addNotRetryableExceptions(InvalidSessionEventException.class);

        ExponentialBackOff untilRedisRecovers = new ExponentialBackOff(1000, 2.0);
        untilRedisRecovers.setMaxInterval(5000);
        // null이면 위의 기본 백오프를 쓴다
        handler.setBackOffFunction((record, e) -> redisUnavailable(e) ? untilRedisRecovers : null);
        // 핸들러는 재시도마다 스택을 남기므로 낮추고 아래 리스너에서 남긴다
        handler.setLogLevel(KafkaException.Level.DEBUG);
        handler.setRetryListeners(new FailureLog());
        return handler;
    }

    static boolean redisUnavailable(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof RedisConnectionFailureException
                    || cause instanceof QueryTimeoutException
                    || cause instanceof RedisLoadingException) {
                return true;
            }
        }
        return false;
    }

    private static final class FailureLog implements RetryListener {

        @Override
        public void failedDelivery(ConsumerRecord<?, ?> record, Exception e, int attempt) {
            if (!redisUnavailable(e)) {
                log.warn(
                        "이벤트 처리 실패: topic={} partition={} offset={} attempt={} cause={}",
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        attempt,
                        String.valueOf(e.getCause()));
            } else if (attempt == 1 || attempt % LOG_EVERY_ATTEMPTS == 0) {
                log.warn(
                        "Redis에 접근할 수 없어 이벤트 처리를 재시도한다: topic={} partition={} offset={} attempt={} cause={}",
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        attempt,
                        String.valueOf(e.getCause()));
            }
        }

        @Override
        public void recovered(ConsumerRecord<?, ?> record, Exception e) {
            log.error(
                    "이벤트를 DLT로 보냈다: topic={} partition={} offset={}",
                    record.topic(),
                    record.partition(),
                    record.offset(),
                    e);
        }
    }
}
