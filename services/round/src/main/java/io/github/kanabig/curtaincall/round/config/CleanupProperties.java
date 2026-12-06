package io.github.kanabig.curtaincall.round.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 끝난 라운드의 회차 정리. 라운드가 끝날 때 돌고, {@code interval} 주기 실행은 놓친 것을 거두는 안전망이다.
 *
 * @param keep 끝난 라운드 중 최근 이 개수는 회차를 남긴다. 진행 중인 라운드는 세지 않는다(회차는 끝나기 전에는 지우지 않는다)
 * @param interval 안전망 주기. 삭제 호출이 실패했거나 재시작으로 종료 시점 실행을 놓쳤을 때 이 안에 다시 시도한다
 * @param batch 한 번에 지우는 라운드 수
 * @param collectGrace 결과 집계가 없는 라운드는 끝난 뒤 이 시간이 지나야 지운다(집계가 이 안에서 끝난다)
 */
@ConfigurationProperties("round.cleanup")
public record CleanupProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("5") int keep,
        @DefaultValue("30s") Duration interval,
        @DefaultValue("3") int batch,
        @DefaultValue("1h") Duration collectGrace) {}
