package io.github.kanabig.curtaincall.payment.entity;

/** {@code PaymentCancelRejected}의 reason 값(spec/events.md). */
public enum CancelRejectReason {
    PAYMENT_NOT_FOUND,
    PAYMENT_ID_MISMATCH,
    NOT_APPROVED
}
