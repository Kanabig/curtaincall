package io.github.kanabig.curtaincall.round.config;

import io.github.kanabig.curtaincall.round.domain.Scale;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 크기별 라운드 설정({@code round.scales.<size>}). 좌석 수와 등급은 여기에 두지 않고 좌석 템플릿에서 읽는다.
 */
@ConfigurationProperties("round.scales")
public record ScaleProperties(Settings small, Settings medium, Settings large) {

    /** 크기마다 설정이 있어야 한다. 빠지면 기동이 실패한다. */
    public ScaleProperties {
        for (Scale scale : Scale.values()) {
            Settings found = switch (scale) {
                case SMALL -> small;
                case MEDIUM -> medium;
                case LARGE -> large;
            };
            if (found == null) {
                throw new IllegalStateException(
                        "round.scales." + scale.name().toLowerCase(java.util.Locale.ROOT) + " 설정이 없다");
            }
        }
    }

    /**
     * @param layoutKey 좌석 템플릿 키
     * @param bots 목표 경쟁자 수. 대기실이 끝날 때 봇 수 = max(0, bots - 참가 사용자 수)
     * @param admissionPerSecond 회차의 초당 입장 수
     * @param maxActiveUsers 회차의 동시 입장 상한
     * @param prices 등급별 가격. 비우면 템플릿의 모든 등급에 기본 가격을 붙인다. 채우면 등급이 템플릿과 같아야 한다
     */
    public record Settings(
            String layoutKey,
            @DefaultValue("50") int bots,
            @DefaultValue("30") int admissionPerSecond,
            @DefaultValue("200") int maxActiveUsers,
            @DefaultValue Phases phases,
            Map<String, Integer> prices) {

        public Settings {
            prices = prices == null ? Map.of() : Map.copyOf(prices);
        }
    }

    /** 단계별 길이. 오픈은 매진되지 않아도 이 길이를 넘으면 끝난다. */
    public record Phases(
            @DefaultValue("30s") Duration waiting,
            @DefaultValue("120s") Duration open,
            @DefaultValue("5s") Duration soldOut,
            @DefaultValue("20s") Duration release,
            @DefaultValue("20s") Duration result) {}

    public Settings of(Scale scale) {
        return switch (scale) {
            case SMALL -> small;
            case MEDIUM -> medium;
            case LARGE -> large;
        };
    }
}
