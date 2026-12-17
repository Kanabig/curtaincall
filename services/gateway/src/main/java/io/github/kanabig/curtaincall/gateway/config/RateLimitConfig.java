package io.github.kanabig.curtaincall.gateway.config;

import io.github.kanabig.curtaincall.gateway.filter.ClientIp;
import io.github.kanabig.curtaincall.gateway.filter.ProblemWriter;
import io.github.kanabig.curtaincall.gateway.filter.RateLimitFilter;
import io.github.kanabig.curtaincall.gateway.filter.TokenBucketLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** [GW-2] IP 한도는 인증보다 먼저(401 연타도 막는다), 계정 한도는 인증 필터가 X-User-Id를 넣은 뒤에 건다. */
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

    static final String USER_ID_HEADER = "X-User-Id";
    private static final PathPattern QUEUE_POLL =
            PathPatternParser.defaultInstance.parse("/api/v1/queue/sessions/{sessionId}/entries/me");

    private static final PathPattern LOBBY_HEARTBEAT =
            PathPatternParser.defaultInstance.parse("/api/v1/rounds/lobby/heartbeat");

    private static final PathPattern ROUND_LIST = PathPatternParser.defaultInstance.parse("/api/v1/rounds");

    private static final PathPattern GUEST_ISSUE = PathPatternParser.defaultInstance.parse("/api/v1/auth/guest");

    private static final PathPattern ADMIN = PathPatternParser.defaultInstance.parse("/api/v1/admin/**");

    @Bean
    RateLimitFilter ipRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "ip",
                Ordered.HIGHEST_PRECEDENCE + 5,
                properties.ip(),
                exchange -> isQueuePoll(exchange)
                                || isGuestIssue(exchange)
                                || isLobbyHeartbeat(exchange)
                                || isRoundList(exchange)
                                || isAdmin(exchange)
                        ? null
                        : ClientIp.resolve(exchange.getRequest(), properties.trustForwardedFor()),
                limiter,
                problems,
                meters);
    }

    /** 폴링 전용 IP 한도. 키가 "ip:poll:<IP>"라 일반 IP 버킷과 섞이지 않는다. */
    @Bean
    RateLimitFilter ipPollRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "ip:poll",
                Ordered.HIGHEST_PRECEDENCE + 6,
                properties.ipPoll(),
                exchange -> isQueuePoll(exchange)
                        ? ClientIp.resolve(exchange.getRequest(), properties.trustForwardedFor())
                        : null,
                limiter,
                problems,
                meters);
    }

    /** 게스트 발급 전용 IP 한도. 키가 "ip:guest:<IP>"라 일반 IP 버킷과 섞이지 않는다. */
    @Bean
    RateLimitFilter ipGuestRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "ip:guest",
                Ordered.HIGHEST_PRECEDENCE + 7,
                properties.ipGuest(),
                exchange -> isGuestIssue(exchange)
                        ? ClientIp.resolve(exchange.getRequest(), properties.trustForwardedFor())
                        : null,
                limiter,
                problems,
                meters);
    }

    /** 대기실 참가 확인 전용 IP 한도. 키가 "ip:lobby:<IP>"라 일반 IP 버킷과 섞이지 않는다. */
    @Bean
    RateLimitFilter ipLobbyRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "ip:lobby",
                Ordered.HIGHEST_PRECEDENCE + 8,
                properties.ipLobby(),
                exchange -> isLobbyHeartbeat(exchange)
                        ? ClientIp.resolve(exchange.getRequest(), properties.trustForwardedFor())
                        : null,
                limiter,
                problems,
                meters);
    }

    /** 라운드 목록 전용 IP 한도. 키가 "ip:rounds:<IP>"라 일반 IP 버킷과 섞이지 않는다. */
    @Bean
    RateLimitFilter ipRoundsRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "ip:rounds",
                Ordered.HIGHEST_PRECEDENCE + 9,
                properties.ipRounds(),
                exchange -> isRoundList(exchange)
                        ? ClientIp.resolve(exchange.getRequest(), properties.trustForwardedFor())
                        : null,
                limiter,
                problems,
                meters);
    }

    /** 관리자 경로 전용 IP 한도. 키가 "ip:admin:<IP>"라 같은 IP의 일반 요청이 한도를 다 써도 회차 생성·닫기는 막히지 않는다. */
    @Bean
    RateLimitFilter ipAdminRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "ip:admin",
                Ordered.HIGHEST_PRECEDENCE + 4,
                properties.ipAdmin(),
                exchange -> isAdmin(exchange)
                        ? ClientIp.resolve(exchange.getRequest(), properties.trustForwardedFor())
                        : null,
                limiter,
                problems,
                meters);
    }

    /** /api/v1/admin/**. */
    private static boolean isAdmin(ServerWebExchange exchange) {
        return ADMIN.matches(exchange.getRequest().getPath().pathWithinApplication());
    }

    /** GET /api/v1/rounds. */
    private static boolean isRoundList(ServerWebExchange exchange) {
        return HttpMethod.GET.equals(exchange.getRequest().getMethod())
                && ROUND_LIST.matches(exchange.getRequest().getPath().pathWithinApplication());
    }

    /** POST /api/v1/rounds/lobby/heartbeat. */
    private static boolean isLobbyHeartbeat(ServerWebExchange exchange) {
        return HttpMethod.POST.equals(exchange.getRequest().getMethod())
                && LOBBY_HEARTBEAT.matches(exchange.getRequest().getPath().pathWithinApplication());
    }

    /** POST /api/v1/auth/guest. */
    private static boolean isGuestIssue(ServerWebExchange exchange) {
        return HttpMethod.POST.equals(exchange.getRequest().getMethod())
                && GUEST_ISSUE.matches(exchange.getRequest().getPath().pathWithinApplication());
    }

    /** GET /api/v1/queue/sessions/{id}/entries/me. 화면이 주기적으로 부르는 순번 조회다. */
    private static boolean isQueuePoll(ServerWebExchange exchange) {
        return HttpMethod.GET.equals(exchange.getRequest().getMethod())
                && QUEUE_POLL.matches(exchange.getRequest().getPath().pathWithinApplication());
    }

    @Bean
    RateLimitFilter userRateLimitFilter(
            RateLimitProperties properties, TokenBucketLimiter limiter, ProblemWriter problems, MeterRegistry meters) {
        return new RateLimitFilter(
                "user",
                Ordered.HIGHEST_PRECEDENCE + 20,
                properties.user(),
                exchange -> exchange.getRequest().getHeaders().getFirst(USER_ID_HEADER),
                limiter,
                problems,
                meters);
    }
}
