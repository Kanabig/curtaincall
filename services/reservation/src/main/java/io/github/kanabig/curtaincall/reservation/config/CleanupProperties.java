package io.github.kanabig.curtaincall.reservation.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 삭제된 회차의 재고·주문 정리 설정.
 *
 * @param settle 삭제 이벤트를 받은 뒤 정리를 시작하기까지 기다리는 시간. 삭제는 닫기 완료(CLOSED) 뒤에만 오고 닫힌 회차에는 새 쓰기가 없어 기본 0이다
 * @param retryDelay 진행 중인 일이 남아 미룬 회차를 다시 보기까지의 간격
 * @param postponeWarnThreshold 한 회차의 정리를 이 횟수 넘게 미루면 정체 지표에 센다. 결제·환불 메시지가 DLT에 갇힌 경우를 알아채려는 값
 * @param chunkSize 한 번에 지우는 행 수
 * @param chunkPause 청크 사이 쉬는 시간. 다른 트랜잭션과 락을 오래 다투지 않게 한다
 * @param idempotencyRetention 이 시간이 지난 멱등 키는 지운다. 사용자 단위 키라 회차 삭제와 함께 지울 수 없어 나이로 정리한다
 * @param markerRetention 정리를 마친 회차의 DELETED 마커를 남기는 기간. 마커는 삭제 뒤에 도착한 이전 이벤트가 회차를 다시 등록하지 못하게 막는다. 그런 이벤트는 DLT 메시지를 원 토픽 끝에 다시 넣을 때(DLT 토픽 보존 기본 7일)와, 오프셋을 되돌렸는데 processed_event 보존(7일)이 지난 Created는 다시 처리되고 SessionDeleted는 중복으로 건너뛸 때 온다. 그래서 두 보존 기간보다 짧게 두지 않는다. 줄여도 아끼는 것은 회차당 1행이다. event.session은 compaction만 쓰는 토픽이라 이 기간과 상관없다
 * @param closingStall 회차가 닫히는 중(CLOSING)인 채 이 시간을 넘기면 지표에 센다. 점유 TTL과 결제 응답 대기보다 길게 둔다
 */
@ConfigurationProperties("curtaincall.cleanup")
public record CleanupProperties(
        @DefaultValue("0s") Duration settle,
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
