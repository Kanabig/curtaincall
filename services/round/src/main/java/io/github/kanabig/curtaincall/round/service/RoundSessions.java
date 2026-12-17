package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.error.RoundErrorCode;
import io.github.kanabig.curtaincall.round.error.UpstreamErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** 라운드 회차 생성·닫기·삭제와 좌석 맵 조회. 관리자 계정으로 gateway의 관리 경로를 부른다. */
@Service
public class RoundSessions {

    private static final Logger log = LoggerFactory.getLogger(RoundSessions.class);

    private static final int DEFAULT_PRICE = 10_000;

    private final GatewayClient gateway;
    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final LayoutCatalog layouts;
    private final Clock clock;
    private final ReentrantLock adminLock = new ReentrantLock();
    private volatile String adminToken;
    private volatile Instant adminTokenExpiresAt = Instant.EPOCH;
    private final Map<String, List<SeatInfo>> seatsByLayout = new ConcurrentHashMap<>();

    public RoundSessions(
            GatewayClient gateway,
            RoundProperties properties,
            ScaleProperties scales,
            LayoutCatalog layouts,
            Clock clock) {
        this.gateway = gateway;
        this.properties = properties;
        this.scales = scales;
        this.layouts = layouts;
        this.clock = clock;
        // 설정이 틀리면 라운드마다 실패하지 않고 기동에서 드러나게 한다
        requireCancelWindow();
    }

    private void requireCancelWindow() {
        for (Scale scale : Scale.values()) {
            var phases = scales.of(scale).phases();
            Duration roundLength = phases.open().plus(phases.soldOut()).plus(phases.release());
            if (properties.showOffset().compareTo(Duration.ofHours(24).plus(roundLength)) < 0) {
                throw new IllegalStateException(
                        "round.show-offset은 24시간 + 오픈~취소표 구간 길이 이상이어야 한다: " + properties.showOffset());
            }
        }
    }

    /** 생성 응답을 받지 못해 회차가 만들어졌는지 모른다. 같은 키로 다시 요청하면 된다. */
    public static class CreationUnknownException extends RuntimeException {

        CreationUnknownException(String message) {
            super(message);
        }
    }

    /**
     * 좌석 템플릿의 등급마다 가격을 하나씩 붙여 회차를 만든다. 같은 {@code key}로 다시 부르면 처음 만든 회차를 돌려받는다.
     */
    public long create(Scale scale, Instant saleOpenAt, String key) {
        ScaleProperties.Settings settings = scales.of(scale);
        LayoutCatalog.Layout layout = layouts.load(scale)
                .orElseThrow(() -> new CreationUnknownException("좌석 템플릿을 읽지 못했다: " + settings.layoutKey()));
        List<Map<String, Object>> prices = layout.grades().stream()
                .map(grade -> Map.<String, Object>of(
                        "grade", grade, "price", settings.prices().getOrDefault(grade, DEFAULT_PRICE)))
                .toList();

        Map<String, Object> body = new HashMap<>();
        body.put("layoutKey", layout.key());
        body.put("startAt", showStartAt(saleOpenAt).toString());
        body.put("saleOpenAt", saleOpenAt.toString());
        body.put("prices", prices);
        body.put("admissionPerSecond", settings.admissionPerSecond());
        body.put("maxActiveUsers", settings.maxActiveUsers());

        ApiResponse response = asAdmin(token -> gateway.createSession(token, key, body));
        if (response.ioError() || response.status() >= 500) {
            throw new CreationUnknownException(response.status() + " " + response.code());
        }
        if (!response.ok()) {
            throw upstream(response);
        }
        return response.body().path("sessionId").asLong();
    }

    /**
     * 공연 시작 시각. 취소는 시작일(KST) 전날 23:59까지라 시작일 0시가 취소 기한이다. 시작이 판매 오픈보다 하루 + 라운드 길이 넘게 뒤여야 취소표 구간에 기한이 지나지 않는다. 시작일 0시는 시작 시각보다 최대 24시간
     * 앞서므로 이 조건이면 기한이 오픈 뒤 라운드 길이 이상 남는다.
     */
    public Instant showStartAt(Instant saleOpenAt) {
        return saleOpenAt.plus(properties.showOffset());
    }

    /**
     * 새 점유·주문을 받지 않게 닫는다. 닫은 회차에 다시 불러도 같다. 실패해도 던지지 않는다. 닫히지 않은 회차는 삭제가 409라 정리에서 다시 닫는다.
     */
    public void close(long sessionId) {
        try {
            ApiResponse response = asAdmin(token -> gateway.closeSession(token, sessionId));
            if (!response.ok() && response.status() != 404) {
                log.warn("라운드 회차 {} 닫기 실패: {} {}", sessionId, response.status(), response.code());
            }
        } catch (RuntimeException e) {
            log.warn("라운드 회차 {} 닫기 실패: {}", sessionId, e.toString());
        }
    }

    /**
     * 회차를 지운다. 닫기가 끝난(CLOSED) 회차만 지워지고, 이미 없는 회차(404)도 지운 것으로 본다. 응답을 못 받았거나 거절되면 false라 다음 주기에 다시 한다.
     */
    public boolean delete(long sessionId) {
        ApiResponse response = asAdmin(token -> gateway.deleteSession(token, sessionId));
        if (response.ok() || response.status() == 404) {
            return true;
        }
        if (response.status() == 409 && "SESSION_NOT_CLOSED".equals(response.code())) {
            // 닫기 확인을 기다리는 중이거나 닫기 호출이 실패했던 회차다. 닫기는 멱등이라 다시 부르고 다음 주기에 지운다
            log.info("라운드 회차 {}의 닫기가 끝나지 않아 다시 닫고 다음 주기에 지운다", sessionId);
            close(sessionId);
            return false;
        }
        log.warn("라운드 회차 {} 삭제 실패: {} {}", sessionId, response.status(), response.code());
        return false;
    }

    /**
     * 회차 ID를 모르는 라운드의 회차를 생성 키로 찾아 지운다. 그 키의 회차가 없으면 지울 것이 없으므로 true다.
     */
    public boolean deleteByKey(String key) {
        ApiResponse response = asAdmin(token -> gateway.findSession(token, key));
        if (response.status() == 404 && response.is("SESSION_NOT_FOUND")) {
            return true;
        }
        if (!response.ok()) {
            log.warn("라운드 회차 조회 실패 key={}: {} {}", key, response.status(), response.code());
            return false;
        }
        return delete(response.body().path("sessionId").asLong());
    }

    /**
     * 회차의 좌석. 구역은 처음 나온 순서가 앞쪽이다. 좌석 ID는 좌석 템플릿 안의 번호라 같은 템플릿의 회차는 좌석이 같으므로 템플릿 키마다 한 번만 읽는다. 좌석 수가 템플릿과 다르면 남기지 않는다.
     */
    public List<SeatInfo> seats(Scale scale, long sessionId) {
        String layoutKey = scales.of(scale).layoutKey();
        List<SeatInfo> cached = seatsByLayout.get(layoutKey);
        if (cached != null) {
            return cached;
        }
        ApiResponse response = gateway.seatMap(sessionId);
        if (!response.ok() || response.body() == null || !response.body().isArray()) {
            throw new BusinessException(RoundErrorCode.ROUND_UNAVAILABLE, "좌석 배치를 읽지 못했다");
        }
        Map<String, Integer> ranks = new HashMap<>();
        List<SeatInfo> seats = new ArrayList<>();
        for (JsonNode seat : response.body()) {
            int rank = ranks.computeIfAbsent(seat.path("section").asString(""), key -> ranks.size());
            seats.add(new SeatInfo(seat.path("seatId").asLong(), rank));
        }
        List<SeatInfo> loaded = List.copyOf(seats);
        // 재시작 전에 다른 템플릿으로 만든 회차를 읽었을 수 있다
        if (layouts.find(scale).filter(l -> l.seatCount() == loaded.size()).isPresent()) {
            seatsByLayout.put(layoutKey, loaded);
        }
        return loaded;
    }

    /** 관리자 토큰이 거절되면(401) 다시 로그인해 한 번 더 부른다. */
    private ApiResponse asAdmin(Function<String, ApiResponse> call) {
        ApiResponse response = call.apply(adminToken());
        if (response.status() == 401) {
            adminTokenExpiresAt = Instant.EPOCH;
            response = call.apply(adminToken());
        }
        return response;
    }

    /** synchronized가 아니라 ReentrantLock이다. 로그인 응답을 기다리는 동안 가상 스레드가 캐리어를 붙들지 않게 한다. */
    private String adminToken() {
        adminLock.lock();
        try {
            return loadAdminToken();
        } finally {
            adminLock.unlock();
        }
    }

    private String loadAdminToken() {
        if (adminToken != null && adminTokenExpiresAt.minusSeconds(60).isAfter(clock.instant())) {
            return adminToken;
        }
        if (properties.adminEmail().isBlank() || properties.adminPassword().isBlank()) {
            throw new BusinessException(RoundErrorCode.ROUND_UNAVAILABLE, "관리자 계정이 설정되지 않았다");
        }
        ApiResponse login = gateway.login(properties.adminEmail(), properties.adminPassword());
        if (!login.ok()) {
            log.warn("관리자 로그인 실패: {} {}", login.status(), login.code());
            throw new BusinessException(RoundErrorCode.ROUND_UNAVAILABLE, "관리자 로그인에 실패했다");
        }
        adminToken = login.text("accessToken");
        adminTokenExpiresAt =
                clock.instant().plusSeconds(login.body().path("expiresIn").asLong(1800));
        return adminToken;
    }

    /** event가 거절한 사유를 그대로 전한다(등급 불일치 400 등). 응답을 못 받았으면 503. */
    private static BusinessException upstream(ApiResponse response) {
        if (response.ioError() || response.status() >= 500 && response.code() == null) {
            return new BusinessException(RoundErrorCode.ROUND_UNAVAILABLE, "라운드 회차를 만들지 못했다");
        }
        HttpStatus status = HttpStatus.resolve(response.status());
        String code = response.code() == null ? "UPSTREAM_ERROR" : response.code();
        String detail = response.text("detail");
        return new BusinessException(
                new UpstreamErrorCode(
                        code, status == null ? HttpStatus.BAD_GATEWAY : status, detail == null ? code : detail),
                detail == null ? code : detail);
    }
}
