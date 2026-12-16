package io.github.kanabig.curtaincall.round.domain;

/** 참가자 한 명의 최종 결과. 확정 주문이 있으면 CONFIRMED, 결제 중 좌석을 놓쳐 환불됐으면 REFUNDED, 확정 뒤 취소했으면 CANCELLED, 나머지는 MISSED다. 확정은 없는데 결제 중인 주문이 있으면 IN_PROGRESS다. */
public enum ResultOutcome {
    CONFIRMED,
    REFUNDED,
    CANCELLED,
    MISSED,
    IN_PROGRESS
}
