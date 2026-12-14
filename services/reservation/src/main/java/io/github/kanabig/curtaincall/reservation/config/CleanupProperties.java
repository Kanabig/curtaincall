package io.github.kanabig.curtaincall.reservation.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 삭제된 회차의 재고·주문 정리 설정.
 *
 * @param settle 삭제 이벤트를 받은 뒤 정리를 시작하기까지 기다리는 시간. 진행 중이던 점유 요청과 점유 통계 flush가 끝나도록 둔다
 * @param retryDelay 진행 중 주문이 있어 미룬 회차를 다시 보기까지의 간격
 * @param postponeWarnThreshold 한 회차의 정리를 이 횟수 넘게 미루면 warn 로그를 남기고 지표에 센다. 결제·환불 메시지가 DLT에 갇힌 경우를 알아채려는 값
 * @param chunkSize 한 번에 지우는 행 수
 * @param chunkPause 청크 사이 쉬는 시간. 다른 트랜잭션과 락을 오래 다투지 않게 한다
 * @param idempotencyRetention 이 시간이 지난 멱등 키는 지운다. 사용자 단위 키라 회차 삭제와 함께 지울 수 없어 나이로 정리한다
 * @param markerRetention 정리를 마친 회차의 DELETED 마커를 남기는 기간. 마커는 뒤늦게 도착한 Created·Updated 이벤트가 재고를 되살리지 못하게 막는다. 이벤트가 이보다 늦게 도착할 수 없는 기간(토픽 보존 기간) 이상이어야 한다. 기준이 삭제 시각이라 마커는 Created·Updated가 발행된 시각보다 뒤에 시작해 기본 7일에도 여유가 있다
 * @param closingStall 회차가 닫히는 중(CLOSING)인 채 이 시간을 넘기면 지표에 센다. 점유 TTL과 결제 응답 대기보다 길게 둔다
 */
@ConfigurationProperties("curtaincall.cleanup")
public record CleanupProperties(
        @DefaultValue("5s") Duration settle,
        @DefaultValue("30s") Duration retryDelay,
        @DefaultValue("10") int postponeWarnThreshold,
        @DefaultValue("1000") int chunkSize,
        @DefaultValue("20ms") Duration chunkPause,
        @DefaultValue("1d") Duration idempotencyRetention,
        @DefaultValue("7d") Duration markerRetention,
        @DefaultValue("10m") Duration closingStall,
        @DefaultValue Scheduler scheduler) {

    public record Scheduler(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("10s") Duration interval) {}
}
