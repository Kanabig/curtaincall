package io.github.kanabig.curtaincall.round.config;

import io.github.kanabig.curtaincall.round.domain.Scale;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 규모별 라운드 규칙. 화면에 보여 주는 값이며 시간 상수는 reservation·queue 설정과 같게 맞춰 둔다(compose의 라운드 시간 프로필).
 * 중형·대형은 항목을 추가하고 {@link #rules(Scale)}에 연결한다.
 */
@ConfigurationProperties("round.scales")
public record ScaleProperties(@DefaultValue Rules small) {

    /**
     * @param seats 좌석 수
     * @param maxTickets 1인 회차당 최대 매수
     * @param holdTtl 좌석 점유 시간
     * @param entryTtl 입장 후 제한 시간(입장 토큰 TTL)
     * @param minHoldRemaining 결제를 시작하려면 점유가 이만큼 남아 있어야 한다(reservation order.min-hold-remaining)
     */
    public record Rules(
            @DefaultValue("70") int seats,
            @DefaultValue("4") int maxTickets,
            @DefaultValue("5m") Duration holdTtl,
            @DefaultValue("10m") Duration entryTtl,
            @DefaultValue("30s") Duration minHoldRemaining) {}

    public Rules rules(Scale scale) {
        return switch (scale) {
            case SMALL -> small;
        };
    }
}
