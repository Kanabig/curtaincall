package io.github.kanabig.curtaincall.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.service.LayoutCatalog;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.ObjectMapper;

class LayoutCatalogTests {

    private static LayoutCatalog catalog(String gatewayUrl, Map<String, String> scaleSettings) {
        Map<String, String> source = new java.util.HashMap<>(scaleSettings);
        source.put("round.gateway-url", gatewayUrl);
        Binder binder = new Binder(new MapConfigurationPropertySource(source));
        RoundProperties properties = binder.bindOrCreate("round", RoundProperties.class);
        ScaleProperties scales = binder.bindOrCreate("round.scales", ScaleProperties.class);
        return new LayoutCatalog(
                new GatewayClient(HttpClient.newHttpClient(), new ObjectMapper(), properties), properties, scales);
    }

    @Test
    @DisplayName("좌석 수와 등급을 템플릿에서 읽는다")
    void readsSeatsAndGrades() throws Exception {
        try (FakeGateway gateway = new FakeGateway(70)) {
            LayoutCatalog.Layout layout =
                    catalog(gateway.url(), Map.of()).load(Scale.SMALL).orElseThrow();
            assertThat(layout.key()).isEqualTo("SMALL@1");
            assertThat(layout.seatCount()).isEqualTo(70);
            assertThat(layout.grades()).isEqualTo(List.of("VIP", "R"));
        }
    }

    @Test
    @DisplayName("설정한 가격의 등급이 템플릿과 다르면 실패한다")
    void rejectsGradeMismatch() throws Exception {
        try (FakeGateway gateway = new FakeGateway(1)) {
            LayoutCatalog catalog = catalog(gateway.url(), Map.of("round.scales.small.prices.VIP", "20000"));
            assertThatThrownBy(() -> catalog.run(null))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("VIP");
            assertThat(catalog.find(Scale.SMALL)).isEmpty();
        }
    }

    @Test
    @DisplayName("없는 템플릿 키는 실패한다")
    void rejectsMissingLayout() throws Exception {
        try (FakeGateway gateway = new FakeGateway(1)) {
            LayoutCatalog catalog = catalog(gateway.url(), Map.of("round.scales.small.layout-key", "MISSING@1"));
            assertThatThrownBy(() -> catalog.run(null)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("event에 닿지 않으면 기동은 넘기고 비워 둔다")
    void unreachableLeavesEmpty() {
        LayoutCatalog catalog = catalog("http://127.0.0.1:1", Map.of());
        catalog.run(null);
        assertThat(catalog.find(Scale.SMALL)).isEmpty();
    }
}
