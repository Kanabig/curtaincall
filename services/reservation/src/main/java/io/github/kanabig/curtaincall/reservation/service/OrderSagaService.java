package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.metrics.MetricNames;
import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import io.github.kanabig.curtaincall.outbox.message.EventTypes;
import io.github.kanabig.curtaincall.reservation.config.OrderProperties;
import io.github.kanabig.curtaincall.reservation.entity.FailureCodes;
import io.github.kanabig.curtaincall.reservation.entity.HeldSeat;
import io.github.kanabig.curtaincall.reservation.entity.Order;
import io.github.kanabig.curtaincall.reservation.entity.OrderStatus;
import io.github.kanabig.curtaincall.reservation.entity.Reservation;
import io.github.kanabig.curtaincall.reservation.entity.ReservationStatus;
import io.github.kanabig.curtaincall.reservation.repository.OrderRepository;
import io.github.kanabig.curtaincall.reservation.repository.OrderSeatRepository;
import io.github.kanabig.curtaincall.reservation.repository.ReservationRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * [RSV-6, RSV-7] 결제 Saga 오케스트레이터. payment의 응답을 받아 주문 상태를 옮기고 다음 명령을 outbox에 남긴다.
 *
 * <p>응답은 중복·순서 뒤바뀜이 올 수 있으므로 주문 행을 잠근 뒤 현재 상태가 기대한 상태일 때만 처리한다. 이미 끝난 주문에 같은 응답이 또 오면 무시한다. 소비는
 * IdempotentConsumer의 트랜잭션 안에서 부른다.
 */
@Service
public class OrderSagaService {

    private static final Logger log = LoggerFactory.getLogger(OrderSagaService.class);
    private static final int RESEND_BATCH = 100;

    private final OrderRepository orders;
    private final OrderSeatRepository seats;
    private final ReservationRepository reservations;
    private final OrderEvents events;
    private final OrderProperties properties;
    private final Clock clock;
    private final Counter stalled;
    private final Counter approvedAfterTerminal;
    private final Counter refundRejected;

    public OrderSagaService(
            OrderRepository orders,
            OrderSeatRepository seats,
            ReservationRepository reservations,
            OrderEvents events,
            OrderProperties properties,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.orders = orders;
        this.seats = seats;
        this.reservations = reservations;
        this.events = events;
        this.properties = properties;
        this.clock = clock;
        this.stalled = Counter.builder(MetricNames.ORDER_PAYMENT_STALLED)
                .description("결제 응답이 없어 재전송 한도를 넘긴 주문 수")
                .register(meterRegistry);
        this.approvedAfterTerminal = Counter.builder(MetricNames.ORDER_APPROVED_AFTER_TERMINAL)
                .description("실패·만료로 끝난 주문에 승인 응답이 온 횟수")
                .register(meterRegistry);
        this.refundRejected = Counter.builder(MetricNames.ORDER_REFUND_REJECTED)
                .description("payment가 환불 명령을 거절한 횟수")
                .register(meterRegistry);
    }

    @Transactional
    public void handlePaymentEvent(EventEnvelope envelope) {
        String name = EventTypes.nameOf(envelope.eventType());
        JsonNode payload = envelope.payload();
        String orderId = text(payload, "orderId", envelope.aggregateId());
        switch (name) {
            case "PaymentApproved" -> onApproved(orderId, text(payload, "paymentId", null));
            case "PaymentFailed" -> onFailed(orderId, text(payload, "paymentId", null), text(payload, "reason", null));
            case "PaymentCancelled" -> onCancelled(orderId);
            case "PaymentCancelRejected" -> onCancelRejected(orderId, text(payload, "reason", null));
            default -> log.warn("처리하지 않는 결제 이벤트다: eventType={}, eventId={}", envelope.eventType(), envelope.eventId());
        }
    }

    /**
     * 응답이 {@code responseTimeout} 동안 없는 명령을 다시 보낸다. 승인 응답은 결제 시작부터 {@code paymentTimeout}까지만 기다리고, 환불 응답은 올 때까지
     * CancelPayment를 보낸다(취소는 멱등이다).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int resendDue() {
        Instant now = clock.instant();
        List<Order> paying = orders.lockResendDue(OrderStatus.PAYMENT_REQUESTED, now, RESEND_BATCH);
        paying.forEach(order -> resendApprove(order, now));
        List<Order> refunding = orders.lockResendDue(OrderStatus.REFUNDING, now, RESEND_BATCH);
        refunding.forEach(order -> resendCancel(order, "SEAT_LOST", now));
        // 사용자 취소는 주문이 CONFIRMED로 끝난 채 예매가 환불을 기다린다
        List<Order> cancelling = orders.lockResendDue(OrderStatus.CONFIRMED, now, RESEND_BATCH);
        int cancelResent = 0;
        for (Order order : cancelling) {
            boolean requested = reservations
                    .lockByOrder(order.orderId())
                    .filter(r -> r.status() == ReservationStatus.CANCEL_REQUESTED)
                    .isPresent();
            if (requested) {
                resendCancel(order, "USER_CANCEL", now);
                cancelResent++;
            } else {
                orders.scheduleResend(order.orderId(), null);
            }
        }
        return paying.size() + refunding.size() + cancelResent;
    }

    private void resendApprove(Order order, Instant now) {
        Instant deadline = order.paymentStartedAt().plus(properties.paymentTimeout());
        if (!now.isBefore(deadline)) {
            giveUp(order, now);
            return;
        }
        // 한도를 넘는 순간 한 번만 알린다
        if (order.commandSentCount() - 1 == properties.maxResends()) {
            stalled.increment();
            log.warn("결제 응답이 없어 재전송 한도를 넘었다: orderId={}, sent={}", order.orderId(), order.commandSentCount());
        }
        seats.renewPaying(
                order.holdId(),
                properties.paymentHoldExtension().isZero() ? null : now.plus(properties.paymentHoldExtension()));
        events.approvePayment(order);
        Instant next = now.plus(properties.responseTimeout());
        orders.recordResend(order.orderId(), next.isAfter(deadline) ? deadline : next, now);
        log.info("결제 응답이 없어 ApprovePayment를 다시 보낸다: orderId={}", order.orderId());
    }

    /** 승인 응답을 포기한다. 승인됐다면 환불은 CancelPayment를 받은 payment가 맡는다. */
    private void giveUp(Order order, Instant now) {
        seats.releaseHeld(order.holdId());
        transition(order, OrderStatus.FAILED, now);
        orders.completePayment(order.orderId(), null);
        orders.recordFailure(order.orderId(), FailureCodes.PAYMENT_TIMEOUT);
        events.cancelPayment(order, null, "PAYMENT_TIMEOUT");
        log.warn("결제 응답이 없어 주문을 포기한다: orderId={}, sent={}", order.orderId(), order.commandSentCount());
    }

    private void resendCancel(Order order, String reason, Instant now) {
        events.cancelPayment(order, order.paymentId(), reason);
        orders.recordResend(order.orderId(), now.plus(properties.responseTimeout()), now);
        log.info("환불 응답이 없어 CancelPayment를 다시 보낸다: orderId={}, reason={}", order.orderId(), reason);
    }

    private void onApproved(String orderId, String paymentId) {
        Order order = lockExpecting(orderId, OrderStatus.PAYMENT_REQUESTED, "PaymentApproved");
        if (order == null) {
            return;
        }
        Instant now = clock.instant();
        List<HeldSeat> held = seats.lockByHold(order.holdId());
        boolean allMine = held.size() == order.seatIds().size()
                && held.stream()
                        .allMatch(s -> "HELD".equals(s.status())
                                && Long.valueOf(order.userId()).equals(s.holderId()));
        if (allMine && seats.markSold(order.holdId()) == order.seatIds().size()) {
            transition(order, OrderStatus.CONFIRMED, now);
            orders.completePayment(orderId, paymentId);
            String reservationId = "rsv_" + UUID.randomUUID().toString().replace("-", "");
            orders.insertReservation(reservationId, order, now);
            events.reservationConfirmed(order, reservationId);
            return;
        }
        // 좌석을 잃었다. 돈은 나갔으므로 FAILED로 끝내지 않고 환불까지 간다
        seats.releaseHeld(order.holdId());
        transition(order, OrderStatus.REFUNDING, now);
        orders.completePayment(orderId, paymentId);
        orders.scheduleResend(orderId, now.plus(properties.responseTimeout()));
        events.cancelPayment(order, paymentId, "SEAT_LOST");
        log.warn("승인됐으나 좌석이 없어 환불한다: orderId={}", orderId);
    }

    private void onFailed(String orderId, String paymentId, String reason) {
        Order order = lockExpecting(orderId, OrderStatus.PAYMENT_REQUESTED, "PaymentFailed");
        if (order == null) {
            return;
        }
        seats.releaseHeld(order.holdId());
        transition(order, OrderStatus.FAILED, clock.instant());
        orders.completePayment(orderId, paymentId);
        orders.recordFailure(orderId, FailureCodes.fromPaymentReason(reason));
    }

    private void onCancelled(String orderId) {
        Order order = orders.lock(orderId).orElse(null);
        if (order == null) {
            log.warn("없는 주문의 결제 이벤트를 무시한다: orderId={}, event=PaymentCancelled", orderId);
            return;
        }
        if (order.status() == OrderStatus.REFUNDING) {
            // 좌석 소실 보상(SEAT_LOST)의 환불 완료
            transition(order, OrderStatus.REFUNDED, clock.instant());
            orders.scheduleResend(orderId, null);
            events.orderRefunded(order);
            return;
        }
        // 사용자 취소(USER_CANCEL)의 환불 완료. 주문은 CONFIRMED로 끝나 있고 상태는 예매에 있다
        Reservation reservation = reservations.lockByOrder(orderId).orElse(null);
        if (reservation == null || reservation.status() != ReservationStatus.CANCEL_REQUESTED) {
            log.info("이미 지나간 상태라 무시한다: orderId={}, event=PaymentCancelled, status={}", orderId, order.status());
            return;
        }
        orders.scheduleResend(orderId, null);
        completeUserCancel(order, reservation);
    }

    /** payment가 환불 명령을 처리할 수 없다고 답했다. 환불이 없었으므로 사용자 취소는 예매와 좌석을 그대로 둔다. */
    private void onCancelRejected(String orderId, String reason) {
        Order order = orders.lock(orderId).orElse(null);
        if (order == null) {
            log.warn("없는 주문의 결제 이벤트를 무시한다: orderId={}, event=PaymentCancelRejected", orderId);
            return;
        }
        if (order.status() == OrderStatus.REFUNDING) {
            transition(order, OrderStatus.REFUND_FAILED, clock.instant());
        } else {
            Reservation reservation = reservations.lockByOrder(orderId).orElse(null);
            if (reservation == null || reservation.status() != ReservationStatus.CANCEL_REQUESTED) {
                log.info(
                        "이미 지나간 상태라 무시한다: orderId={}, event=PaymentCancelRejected, status={}", orderId, order.status());
                return;
            }
            if (!reservations.transition(
                    reservation.reservationId(), ReservationStatus.CANCEL_REQUESTED, ReservationStatus.CONFIRMED)) {
                throw new IllegalStateException("예매 상태가 바뀌었다: " + reservation.reservationId());
            }
        }
        orders.scheduleResend(orderId, null);
        refundRejected.increment();
        log.error("환불이 거절됐다: orderId={}, reason={}, status={}", orderId, reason, order.status());
    }

    /** 환불이 끝났으니 좌석을 푼다. 좌석이 환불보다 먼저 풀리지 않도록 이 경로 하나에서만 푼다. */
    private void completeUserCancel(Order order, Reservation reservation) {
        seats.lockByHold(order.holdId());
        int released = seats.releaseSold(order.holdId());
        if (released != reservation.seatIds().size()) {
            // SOLD 좌석은 아무도 건드리지 않으므로 생기면 안 된다. 환불은 끝났으니 예매는 마무리하고 눈에 띄게 남긴다
            log.error(
                    "취소한 예매의 좌석 수가 맞지 않는다: reservationId={}, expected={}, released={}",
                    reservation.reservationId(),
                    reservation.seatIds().size(),
                    released);
        }
        if (!reservations.transition(
                reservation.reservationId(), ReservationStatus.CANCEL_REQUESTED, ReservationStatus.CANCELLED)) {
            throw new IllegalStateException("예매 상태가 바뀌었다: " + reservation.reservationId());
        }
        events.reservationCancelled(order, reservation);
        log.info("예매 취소를 마쳤다: reservationId={}", reservation.reservationId());
    }

    /** 주문을 잠그고 기대한 상태일 때만 돌려준다. 없는 주문이거나 이미 지나간 상태면 null(무시). */
    private Order lockExpecting(String orderId, OrderStatus expected, String eventName) {
        Order order = orders.lock(orderId).orElse(null);
        if (order == null) {
            log.warn("없는 주문의 결제 이벤트를 무시한다: orderId={}, event={}", orderId, eventName);
            return null;
        }
        if (order.status() != expected) {
            if ("PaymentApproved".equals(eventName)
                    && (order.status() == OrderStatus.FAILED || order.status() == OrderStatus.EXPIRED)) {
                // 결제는 승인됐는데 주문은 실패로 끝난 상태. 돈이 남지 않게 환불을 다시 요청한다
                approvedAfterTerminal.increment();
                log.warn("종결된 주문에 승인이 와서 환불을 요청한다: orderId={}, status={}", orderId, order.status());
                events.cancelPayment(order, null, "PAYMENT_TIMEOUT");
                return null;
            }
            log.info("이미 지나간 상태라 무시한다: orderId={}, event={}, status={}", orderId, eventName, order.status());
            return null;
        }
        return order;
    }

    private void transition(Order order, OrderStatus to, Instant now) {
        if (!orders.transition(order.orderId(), order.status(), to, now)) {
            throw new IllegalStateException("주문 상태가 바뀌었다: " + order.orderId());
        }
    }

    private static String text(JsonNode payload, String field, String fallback) {
        return payload != null && payload.hasNonNull(field) ? payload.get(field).asText() : fallback;
    }
}
