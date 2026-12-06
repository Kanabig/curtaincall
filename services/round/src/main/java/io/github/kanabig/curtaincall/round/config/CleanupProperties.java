package io.github.kanabig.curtaincall.round.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 끝난 라운드의 회차 정리. 정리는 대기실 중이거나 라운드가 없을 때만 돈다.
 *
 * @param keep 최근 이 개수의 라운드(진행 중 포함)는 회차를 남긴다
 * @param interval 정리 확인 주기
 * @param batch 한 번에 지우는 라운드 수
 * @param openMargin 대기실 중이라도 오픈까지 이 시간보다 적게 남았으면 하지 않는다
 * @param collectGrace 결과 집계가 없는 라운드는 끝난 뒤 이 시간이 지나야 지운다(집계가 이 안에서 끝난다)
 */
@ConfigurationProperties("round.cleanup")
public record CleanupProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("5") int keep,
        @DefaultValue("30s") Duration interval,
        @DefaultValue("3") int batch,
        @DefaultValue("10s") Duration openMargin,
        @DefaultValue("1h") Duration collectGrace) {}
