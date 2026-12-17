package io.github.kanabig.curtaincall.gateway.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * [GW-2] 요청 속도 제한 설정. IP 한도는 같은 공유기·프록시 뒤의 여러 사용자가 함께 쓰므로 계정 한도보다 넉넉하게 둔다.
 *
 * @param ip IP별 토큰 버킷. 대기열 순번 조회(폴링)는 제외한다
 * @param ipPoll 대기열 순번 조회(폴링)만 따로 세는 IP별 토큰 버킷. 같은 공유기 뒤 사용자들의 폴링이 예매 요청의 IP 한도를 쓰지 않게 나눈다
 * @param ipGuest 게스트 발급(POST /api/v1/auth/guest)만 따로 세는 IP별 토큰 버킷. 발급마다 사용자 행이 생기므로 일반 요청보다 훨씬 낮게 둔다
 * @param ipLobby 대기실 참가 확인(POST /api/v1/rounds/lobby/heartbeat)만 따로 세는 IP별 토큰 버킷. 화면이 주기적으로 부르므로 같은 공유기 뒤 사용자가 일반 IP 한도를 쓰지 않게 나눈다
 * @param ipRounds 라운드 목록 조회(GET /api/v1/rounds)만 따로 세는 IP별 토큰 버킷. 로그인 없이 부르는 공개 경로라 일반 IP 한도와 나눈다
 * @param ipAdmin 관리자 경로(/api/v1/admin/**)만 따로 세는 IP별 토큰 버킷. 라운드 엔진은 봇과 같은 IP에서 부르므로 일반 IP 한도와 나눈다
 * @param user 계정별 토큰 버킷
 * @param timeout Redis 호출 제한 시간. 넘으면 통과시킨다
 * @param circuitOpen Redis 호출이 실패한 뒤 이 시간 동안은 호출하지 않고 통과시킨다. 장애 중 요청마다 타임아웃을 기다리지 않게 한다
 * @param trustForwardedFor true면 X-Forwarded-For의 마지막 값을 클라이언트 IP로 쓴다. gateway 앞에 신뢰하는 프록시가 있을 때만 켠다
 */
@ConfigurationProperties("curtaincall.rate-limit")
public record RateLimitProperties(
        @DefaultValue Bucket ip,
        @DefaultValue Bucket ipPoll,
        @DefaultValue Bucket ipGuest,
        @DefaultValue Bucket ipLobby,
        @DefaultValue Bucket ipRounds,
        @DefaultValue Bucket ipAdmin,
        @DefaultValue Bucket user,
        @DefaultValue("250ms") Duration timeout,
        @DefaultValue("2s") Duration circuitOpen,
        @DefaultValue("false") boolean trustForwardedFor) {

    /**
     * @param ratePerSecond 초당 충전 토큰 수
     * @param burst 버킷 용량(순간 허용량)
     */
    public record Bucket(
            @DefaultValue("10") double ratePerSecond,
            @DefaultValue("20") int burst) {}
}
