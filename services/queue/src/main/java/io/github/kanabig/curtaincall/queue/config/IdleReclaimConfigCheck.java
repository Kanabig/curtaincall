package io.github.kanabig.curtaincall.queue.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 회수 시간이 점유 TTL + gateway 활동 기록 간격보다 짧으면 유효한 점유를 가진 사용자가 회수될 수 있어 기동을 막는다.
 * 점유 TTL과 활동 기록 간격은 reservation·gateway 설정이라 비교용 값(hold-ttl, activity-record-interval)을 따로 받는다. 그 서비스들의 값을 바꿀 때 함께 맞춘다.
 */
@Component
public class IdleReclaimConfigCheck {

    public IdleReclaimConfigCheck(
            QueueProperties properties,
            @Value("${curtaincall.queue.hold-ttl:5m}") Duration holdTtl,
            @Value("${curtaincall.queue.activity-record-interval:30s}") Duration recordInterval) {
        check(properties.idleReclaimAfter(), holdTtl, recordInterval);
    }

    static void check(Duration idle, Duration holdTtl, Duration recordInterval) {
        if (idle.isZero()) {
            return;
        }
        Duration needed = holdTtl.plus(recordInterval);
        if (idle.compareTo(needed) < 0) {
            throw new IllegalStateException("idle-reclaim-after(" + idle + ")가 점유 TTL + 활동 기록 간격(" + needed
                    + ")보다 짧다. 유효한 점유가 있는 사용자가 회수될 수 있다");
        }
    }
}
