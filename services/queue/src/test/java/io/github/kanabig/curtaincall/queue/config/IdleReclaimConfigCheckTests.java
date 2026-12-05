package io.github.kanabig.curtaincall.queue.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** QUE-5, QUE-6: 슬롯 회수 시간이 점유 TTL + 활동 기록 간격보다 짧은 설정은 기동 시 거부한다. */
class IdleReclaimConfigCheckTests {

    private static final Duration HOLD_TTL = Duration.ofSeconds(20);
    private static final Duration RECORD = Duration.ofSeconds(30);

    @Test
    @DisplayName("회수 시간이 점유 TTL + 기록 간격보다 짧으면 기동에 실패한다")
    void rejectsShortReclaim() {
        assertThatThrownBy(() -> IdleReclaimConfigCheck.check(Duration.ofSeconds(49), HOLD_TTL, RECORD))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("같거나 길면 통과하고, 0(회수 안 함)도 통과한다")
    void acceptsEnoughReclaim() {
        assertThatCode(() -> IdleReclaimConfigCheck.check(Duration.ofSeconds(50), HOLD_TTL, RECORD))
                .doesNotThrowAnyException();
        assertThatCode(() -> IdleReclaimConfigCheck.check(Duration.ZERO, HOLD_TTL, RECORD))
                .doesNotThrowAnyException();
    }
}
