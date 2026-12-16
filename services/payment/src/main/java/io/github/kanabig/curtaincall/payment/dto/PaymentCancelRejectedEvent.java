package io.github.kanabig.curtaincall.payment.dto;

import io.github.kanabig.curtaincall.payment.entity.CancelRejectReason;

/** {@code payment.payment}의 {@code PaymentCancelRejected} payload. paymentId는 명령에 실린 값이라 없을 수 있다. */
public record PaymentCancelRejectedEvent(String orderId, String paymentId, CancelRejectReason reason) {}
