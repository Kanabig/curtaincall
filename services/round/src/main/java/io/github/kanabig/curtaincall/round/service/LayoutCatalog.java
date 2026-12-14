package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Scale;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 크기별 좌석 템플릿의 좌석 수와 등급. 템플릿 버전의 정의는 바뀌지 않아 한 번 읽으면 계속 쓴다. 기동 때 읽고, event에 닿지 않으면 라운드를 열기 전에 다시 읽는다. 템플릿이 없거나 설정한 가격의 등급이 템플릿과 다르면
 * {@link IllegalStateException}이고, 기동 때라면 기동이 실패한다.
 */
@Service
public class LayoutCatalog implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LayoutCatalog.class);

    public record Layout(String key, int seatCount, List<String> grades) {}

    private final GatewayClient gateway;
    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final Map<Scale, Layout> loaded = new ConcurrentHashMap<>();

    public LayoutCatalog(GatewayClient gateway, RoundProperties properties, ScaleProperties scales) {
        this.gateway = gateway;
        this.properties = properties;
        this.scales = scales;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.enabled()) {
            return;
        }
        for (Scale scale : Scale.values()) {
            if (load(scale).isEmpty()) {
                log.warn(
                        "좌석 템플릿 {}을 아직 읽지 못했다. 라운드를 열기 전에 다시 읽는다",
                        scales.of(scale).layoutKey());
            }
        }
    }

    /** 읽어 둔 템플릿. 조회를 일으키지 않는다. */
    public Optional<Layout> find(Scale scale) {
        return Optional.ofNullable(loaded.get(scale));
    }

    /** 읽어 둔 것이 없으면 조회한다. 응답을 받지 못하면 비어 있다. */
    public Optional<Layout> load(Scale scale) {
        Layout cached = loaded.get(scale);
        if (cached != null) {
            return Optional.of(cached);
        }
        ScaleProperties.Settings settings = scales.of(scale);
        ApiResponse response = gateway.layout(settings.layoutKey());
        if (response.status() == 404 && response.is("LAYOUT_NOT_FOUND")) {
            throw new IllegalStateException("좌석 템플릿이 없다: " + settings.layoutKey());
        }
        if (!response.ok() || response.body() == null) {
            return Optional.empty();
        }
        List<String> grades = new ArrayList<>();
        for (JsonNode grade : response.body().path("grades")) {
            grades.add(grade.path("name").asString());
        }
        if (!settings.prices().isEmpty() && !settings.prices().keySet().equals(new HashSet<>(grades))) {
            throw new IllegalStateException("가격의 등급 " + settings.prices().keySet() + "이 좌석 템플릿 " + settings.layoutKey()
                    + "의 등급 " + grades + "과 다르다");
        }
        Layout layout = new Layout(
                settings.layoutKey(), response.body().path("seatCount").asInt(), List.copyOf(grades));
        loaded.put(scale, layout);
        return Optional.of(layout);
    }
}
