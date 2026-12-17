package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.reservation.config.OrderProperties;
import io.github.kanabig.curtaincall.reservation.dto.OrderDetailResponse;
import io.github.kanabig.curtaincall.reservation.dto.OrderResponse;
import io.github.kanabig.curtaincall.reservation.dto.PaymentStartedResponse;
import io.github.kanabig.curtaincall.reservation.entity.HeldSeat;
import io.github.kanabig.curtaincall.reservation.entity.Order;
import io.github.kanabig.curtaincall.reservation.entity.OrderStatus;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.github.kanabig.curtaincall.reservation.repository.OrderRepository;
import io.github.kanabig.curtaincall.reservation.repository.OrderSeatRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** [RSV-5] 주문 생성과 결제 시작. 결제 결과 처리는 {@link OrderSagaService}가 맡는다. */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orders;
    private final OrderSeatRepository seats;
    private final OrderEvents events;
    private final IdempotentRequests idempotency;
    private final OrderProperties properties;
    private final SessionFence fence;
    private final Clock clock;
    private final DeadlockRetry deadlockRetry;

    public OrderService(
            OrderRepository orders,
            OrderSeatRepository seats,
            OrderEvents events,
            IdempotentRequests idempotency,
            OrderProperties properties,
            Clock clock,
            SessionFence fence,
            DeadlockRetry deadlockRetry) {
        this.orders = orders;
        this.seats = seats;
        this.events = events;
        this.idempotency = idempotency;
        this.properties = properties;
        this.clock = clock;
        this.fence = fence;
        this.deadlockRetry = deadlockRetry;
    }

    public OrderResponse createOrder(long userId, Long entrySessionId, String idempotencyKey, String holdId) {
        return deadlockRetry.run(
                "order_create",
                () -> idempotency.execute(
                        userId,
                        "order:create",
                        idempotencyKey,
                        OrderResponse.class,
                        () -> create(userId, entrySessionId, holdId)));
    }

    public PaymentStartedResponse startPayment(
            long userId, Long entrySessionId, String orderId, String idempotencyKey, String cardToken) {
        return deadlockRetry.run(
                "order_pay",
                () -> idempotency.execute(
                        userId,
                        "order:pay:" + orderId,
                        idempotencyKey,
                        PaymentStartedResponse.class,
                        () -> beginPayment(userId, entrySessionId, orderId, cardToken)));
    }

    @Transactional(readOnly = true)
    public OrderDetailResponse get(long userId, String orderId) {
        Order order = orders.find(orderId).orElseThrow(OrderService::notFound);
        if (order.userId() != userId) {
            throw notFound();
        }
        return OrderDetailResponse.from(order);
    }

    /** 한 번에 정리하는 만료 주문 수의 상한. 이보다 많으면 호출하는 쪽이 이어서 부른다. */
    public static final int EXPIRE_BATCH = 500;

    /** 점유가 만료된 채 결제를 시작하지 않은 주문을 최대 {@link #EXPIRE_BATCH}건 EXPIRED로 정리한다. 좌석은 건드리지 않는다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int expireOverdue() {
        return orders.expirePending(clock.instant(), EXPIRE_BATCH);
    }

    private OrderResponse create(long userId, Long entrySessionId, String holdId) {
        // 주문의 회차는 입장 토큰의 회차와 같아야 하므로(아래 검사) 좌석을 읽기 전에 그 회차를 잠근다. 토큰이 없으면 아래에서 거절한다
        SessionFence.Gate session = lockEntrySession(entrySessionId);
        List<HeldSeat> held = seats.lockByHold(holdId);
        // 좌석 락을 잡은 뒤에 확인해야 앞선 트랜잭션이 커밋한 주문이 보인다(잠금 읽기 전에 읽으면 RR 읽기 뷰가 먼저 잡힌다)
        if (orders.existsByHold(holdId)) {
            throw new BusinessException(ReservationErrorCode.ORDER_ALREADY_EXISTS);
        }
        if (held.isEmpty()
                || held.stream()
                        .anyMatch(s -> !"HELD".equals(s.status())
                                || !Long.valueOf(userId).equals(s.holderId()))) {
            throw new BusinessException(ReservationErrorCode.HOLD_NOT_FOUND);
        }
        EntrySession.require(entrySessionId, held.get(0).sessionId());
        session.requireOpen();
        Instant now = clock.instant();
        Instant expiresAt = earliestExpiry(held);
        if (!expiresAt.isAfter(now)) {
            throw new BusinessException(ReservationErrorCode.HOLD_EXPIRED);
        }
        Order order = new Order(
                "ord_" + UUID.randomUUID().toString().replace("-", ""),
                holdId,
                userId,
                held.get(0).sessionId(),
                held.stream().map(HeldSeat::seatId).toList(),
                held.stream().mapToLong(HeldSeat::price).sum(),
                OrderStatus.PENDING_PAYMENT,
                expiresAt,
                null,
                null,
                0,
                null,
                null);
        try {
            orders.insert(order);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ReservationErrorCode.ORDER_ALREADY_EXISTS);
        }
        return OrderResponse.from(order);
    }

    private PaymentStartedResponse beginPayment(long userId, Long entrySessionId, String orderId, String cardToken) {
        SessionFence.Gate session = lockEntrySession(entrySessionId);
        Order order = orders.lock(orderId).orElseThrow(OrderService::notFound);
        if (order.userId() != userId) {
            throw notFound();
        }
        EntrySession.require(entrySessionId, order.sessionId());
        session.requireOpen();
        if (order.status() != OrderStatus.PENDING_PAYMENT) {
            throw new BusinessException(ReservationErrorCode.ORDER_NOT_PAYABLE);
        }
        // 새 점유의 한도 계산과 표시가 엇갈리지 않도록 점유와 같은 순서로 한도 행을 먼저 잠근다.
        // 잠금을 기다리는 동안 만료 경계가 지날 수 있어 현재 시각은 잠근 뒤에 읽는다.
        seats.lockQuota(order.userId(), order.sessionId());
        Instant now = clock.instant();
        secureSeatsForPayment(order, now);
        Instant nextResendAt = now.plus(properties.responseTimeout());
        if (!orders.startPayment(orderId, cardToken, now, nextResendAt)) {
            throw new BusinessException(ReservationErrorCode.ORDER_NOT_PAYABLE);
        }
        events.approvePayment(new Order(
                order.orderId(),
                order.holdId(),
                order.userId(),
                order.sessionId(),
                order.seatIds(),
                order.amount(),
                OrderStatus.PAYMENT_REQUESTED,
                order.holdExpiresAt(),
                cardToken,
                null,
                1,
                null,
                now));
        log.info("결제 시작: orderId={}", orderId);
        return new PaymentStartedResponse(OrderStatus.PAYMENT_REQUESTED);
    }

    /**
     * 결제가 도는 동안 좌석을 한도 계산에 묶는다. 남은 시간이 짧으면 거절하고, 아니면 좌석에 결제 진행 표시를 한다. 결제 도중 점유가 만료돼 같은 사용자가 다른 탭에서 새로 잡은
     * 좌석과 늦은 승인으로 확정된 좌석이 합쳐져 회차당 한도를 넘는 일을 막는다. 주문 상태 전이와 같은 트랜잭션에서, 한도 행을 잠근 뒤에 부른다.
     */
    private void secureSeatsForPayment(Order order, Instant now) {
        List<HeldSeat> held = seats.lockByHold(order.holdId());
        long mine = held.stream()
                .filter(s -> "HELD".equals(s.status())
                        && Long.valueOf(order.userId()).equals(s.holderId()))
                .count();
        if (mine < order.seatIds().size()) {
            throw new BusinessException(ReservationErrorCode.HOLD_EXPIRED);
        }
        Instant expiresAt = earliestExpiry(held);
        if (!expiresAt.isAfter(now)) {
            throw new BusinessException(ReservationErrorCode.HOLD_EXPIRED);
        }
        if (expiresAt.isBefore(now.plus(properties.minHoldRemaining()))) {
            throw new BusinessException(ReservationErrorCode.HOLD_EXPIRING);
        }
        int extended = seats.markPaying(order.holdId(), order.userId(), now, minExpiry(now));
        if (extended < order.seatIds().size()) {
            throw new BusinessException(ReservationErrorCode.HOLD_EXPIRED);
        }
    }

    private Instant minExpiry(Instant now) {
        return properties.paymentHoldExtension().isZero() ? null : now.plus(properties.paymentHoldExtension());
    }

    /** 토큰이 없으면 빈 상태를 돌려주고, 거절은 뒤의 {@link EntrySession#require}가 한다. */
    private SessionFence.Gate lockEntrySession(Long entrySessionId) {
        return entrySessionId == null ? new SessionFence.Gate(Optional.empty()) : fence.lock(entrySessionId);
    }

    private static Instant earliestExpiry(List<HeldSeat> held) {
        return held.stream().map(HeldSeat::expiresAt).min(Instant::compareTo).orElseThrow();
    }

    private static BusinessException notFound() {
        return new BusinessException(ReservationErrorCode.ORDER_NOT_FOUND);
    }
}
