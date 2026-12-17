package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.service.LayoutCatalog;
import io.github.kanabig.curtaincall.round.service.RoundSessions;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.ObjectMapper;

class RoundSessionsSeatsTests {

    private static final int SEATS = 70;

    private LayoutCatalog layouts;

    private RoundSessions sessions(FakeGateway gateway) {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
                "round.gateway-url", gateway.url(),
                "round.scales.small.layout-key", "SMALL@1",
                "round.scales.medium.layout-key", "MEDIUM@1",
                "round.scales.large.layout-key", "LARGE@1")));
        RoundProperties properties = binder.bindOrCreate("round", RoundProperties.class);
        ScaleProperties scales = binder.bindOrCreate("round.scales", ScaleProperties.class);
        GatewayClient client = new GatewayClient(HttpClient.newHttpClient(), new ObjectMapper(), properties);
        layouts = new LayoutCatalog(client, properties, scales);
        return new RoundSessions(client, properties, scales, layouts, Clock.systemUTC());
    }

    private static long seatMapCalls(FakeGateway gateway) {
        return gateway.paths.stream().filter(p -> p.endsWith("/seat-map")).count();
    }

    @Test
    @DisplayName("좌석 배치는 크기마다 한 번만 읽는다")
    void readsOncePerLayout() throws Exception {
        try (FakeGateway gateway = new FakeGateway(SEATS)) {
            RoundSessions sessions = sessions(gateway);
            layouts.load(Scale.SMALL);
            layouts.load(Scale.MEDIUM);

            var first = sessions.seats(Scale.SMALL, 1);
            assertThat(sessions.seats(Scale.SMALL, 2)).isEqualTo(first).hasSize(SEATS);
            assertThat(seatMapCalls(gateway)).isEqualTo(1);

            sessions.seats(Scale.MEDIUM, 3);
            assertThat(seatMapCalls(gateway)).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("조회 실패는 남기지 않고 다음에 다시 읽는다")
    void failureIsNotCached() throws Exception {
        try (FakeGateway gateway = new FakeGateway(SEATS)) {
            RoundSessions sessions = sessions(gateway);
            layouts.load(Scale.SMALL);
            gateway.failSeatMaps.set(1);

            assertThatThrownBy(() -> sessions.seats(Scale.SMALL, 1)).isInstanceOf(BusinessException.class);
            assertThat(sessions.seats(Scale.SMALL, 1)).hasSize(SEATS);
            assertThat(seatMapCalls(gateway)).isEqualTo(2);
        }
    }
}
