package io.github.kanabig.curtaincall.payment.entity;

/** {@code CancelPayment}의 reason 값(spec/events.md). */
public enum CancelReason {
    SEAT_LOST,
    USER_CANCEL,
    /** 오케스트레이터가 승인 응답을 포기했다. 거절 응답을 보내지 않고, 승인 전이면 의사만 저장한다. */
    PAYMENT_TIMEOUT
}
