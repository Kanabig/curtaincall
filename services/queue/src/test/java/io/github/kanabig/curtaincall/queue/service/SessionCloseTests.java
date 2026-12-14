package io.github.kanabig.curtaincall.queue.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.queue.QueueIntegrationTest;
import io.github.kanabig.curtaincall.queue.config.DltProperties;
import io.github.kanabig.curtaincall.queue.repository.SessionConf;
import io.github.kanabig.curtaincall.queue.repository.SessionConf.Type;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 회차 닫기: 대기열·입장 슬롯 정리, 삭제 뒤 늦게 온 닫기·매진 무시, 소비자별 DLT 이름. */
class SessionCloseTests extends QueueIntegrationTest {

    @Autowired
    private SessionConfService service;

    @Autowired
    private DltProperties dlt;

    @Autowired
    private QueueService queueService;

    @Test
    @DisplayName("[QUE-1] 닫으면 대기열·입장 슬롯·활동 기록이 사라지고 결과 기록은 남으며, 다시 적용해도 같다")
    void closeRemovesQueueKeys() {
        putConf(-1000, 10);
        fillQueueKeys();

        for (int i = 0; i < 2; i++) {
            service.apply(close(2000));

            assertThat(redis.hasKey(key("waiting"))).isFalse();
            assertThat(redis.hasKey(key("seen"))).isFalse();
            assertThat(redis.hasKey(key("active"))).isFalse();
            assertThat(redis.hasKey(key("activity"))).isFalse();
            assertThat(redis.hasKey(key("log"))).isTrue();
            assertThat(redis.getExpire(key("seq"), TimeUnit.SECONDS)).isPositive();
            assertThat(redis.opsForHash().get(key("conf"), "status")).isEqualTo("CLOSING");
            assertThat(redis.opsForSet().isMember("q:open", String.valueOf(sessionId)))
                    .isFalse();
            assertThat(redis.getExpire(key("conf"), TimeUnit.SECONDS)).isPositive();
        }
    }

    @Test
    @DisplayName("[QUE-1] 이전 버전이 남긴 SUSPENDED conf는 설정 이벤트를 거절하고 닫기를 받는다")
    void legacySuspendedConfIsClosed() {
        putConf(-1000, 10);
        redis.opsForHash().put(key("conf"), "status", "SUSPENDED");

        service.apply(new SessionConf(sessionId, Type.UPSERT, 2000, 0, 10, 300));
        assertThat(redis.opsForHash().get(key("conf"), "status")).isEqualTo("SUSPENDED");

        service.apply(close(3000));
        assertThat(redis.opsForHash().get(key("conf"), "status")).isEqualTo("CLOSING");
    }

    @Test
    @DisplayName("[QUE-1] 닫힌 회차는 진입을 거절하고 대기열을 다시 만들지 않는다")
    void enterAfterCloseIsRejected() {
        putConf(-1000, 10);
        service.apply(close(2000));

        assertThatThrownBy(() -> queueService.enter(sessionId, 1L)).isInstanceOf(BusinessException.class);
        assertThat(redis.hasKey(key("waiting"))).isFalse();
    }

    @Test
    @DisplayName("[QUE-1] 삭제된 회차에 온 닫기·매진 이벤트는 conf를 바꾸지 않고 TTL을 유지한다")
    void closeAndAvailabilityAfterDeleteAreIgnored() {
        putConf(-1000, 10);
        service.apply(new SessionConf(sessionId, Type.DELETE, 2000, 0, 0, 0));
        var deleted = redis.opsForHash().entries(key("conf"));

        service.apply(close(3000));
        service.applyAvailability(sessionId, true, 1);

        assertThat(redis.opsForHash().entries(key("conf"))).isEqualTo(deleted);
        assertThat(redis.getExpire(key("conf"), TimeUnit.SECONDS)).isPositive();
    }

    @Test
    @DisplayName("[QUE-8] 설정보다 먼저 온 매진 이벤트는 TTL을 두고 남기며, 설정이 오면 TTL을 없앤다")
    void availabilityBeforeConfExpiresUntilConfArrives() {
        service.applyAvailability(sessionId, true, 1);
        assertThat(redis.getExpire(key("conf"), TimeUnit.SECONDS)).isPositive();

        service.apply(new SessionConf(sessionId, Type.UPSERT, 1000, 0, 10, 300));

        assertThat(redis.getExpire(key("conf"), TimeUnit.SECONDS)).isEqualTo(-1);
        assertThat(redis.opsForHash().get(key("conf"), "soldOut")).isEqualTo("1");
    }

    @Test
    @DisplayName("[QUE-8] 닫힌 회차의 매진 이벤트는 반영하지 않는다")
    void availabilityAfterCloseIsIgnored() {
        putConf(-1000, 10);
        service.apply(close(2000));

        service.applyAvailability(sessionId, true, 1);

        assertThat(redis.opsForHash().get(key("conf"), "soldOut")).isNull();
    }

    @Test
    @DisplayName("conf가 만료된 뒤 닫기를 다시 처리해도 TTL 없는 키가 생기지 않는다")
    void closeWithoutConfExpires() {
        service.apply(close(2000));

        assertThat(redis.getExpire(key("conf"), TimeUnit.SECONDS)).isPositive();
    }

    @Test
    @DisplayName("reservation.session의 DLT는 queue 전용 이름을 쓴다")
    void reservationSessionDltHasServiceName() {
        assertThat(dlt.dltTopic("reservation.session")).isEqualTo("reservation.session.queue.DLT");
    }

    private void fillQueueKeys() {
        redis.opsForZSet().add(key("waiting"), "1", 1);
        redis.opsForZSet().add(key("seen"), "1", 1);
        redis.opsForZSet().add(key("active"), "2", System.currentTimeMillis() + 60_000);
        redis.opsForZSet().add(key("activity"), "2", System.currentTimeMillis());
        redis.opsForHash().put(key("log"), "2:in", "1");
        redis.opsForValue().set(key("seq"), "2");
    }

    private SessionConf close(long version) {
        return new SessionConf(sessionId, Type.CLOSE, version, 0, 0, 0);
    }

    private String key(String suffix) {
        return "q:" + sessionId + ":" + suffix;
    }
}
