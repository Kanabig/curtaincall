package io.github.kanabig.curtaincall.payment.service;

import io.github.kanabig.curtaincall.outbox.message.EventEnvelope;
import io.github.kanabig.curtaincall.outbox.message.EventTypes;
import io.github.kanabig.curtaincall.payment.config.PaymentProperties;
import io.github.kanabig.curtaincall.payment.dto.ApprovePaymentCommand;
import io.github.kanabig.curtaincall.payment.dto.CancelPaymentCommand;
import io.github.kanabig.curtaincall.payment.entity.CancelReason;
import io.github.kanabig.curtaincall.payment.entity.CancelRejectReason;
import io.github.kanabig.curtaincall.payment.entity.Payment;
import io.github.kanabig.curtaincall.payment.repository.PaymentRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * [PAY-1, PAY-3] {@code payment.command}를 처리한다. IdempotentConsumer의 트랜잭션 안에서 호출된다.
 *
 * <p>같은 주문의 ApprovePayment는 payment 행이 하나(order_id UNIQUE)라 PG 승인을 한 번만 시도한다. 이미 있는 주문이면 현재 결과를 다시 응답한다. PG 호출은
 * 트랜잭션 밖에서 하므로 새 결제를 커밋한 뒤에 시작한다.
 */
@Service
@Transactional(readOnly = true)
public class PaymentCommandService {

    private static final Logger log = LoggerFactory.getLogger(PaymentCommandService.class);

    private final PaymentRepository repository;
    private final PaymentEvents events;
    private final PaymentApprovalService approvalService;
    private final PaymentCancelService cancelService;
    private final ObjectMapper objectMapper;
    private final PaymentProperties.Inquiry inquiry;
    private final PaymentProperties.Cancel cancel;
    private final Clock clock;

    public PaymentCommandService(
            PaymentRepository repository,
            PaymentEvents events,
            PaymentApprovalService approvalService,
            PaymentCancelService cancelService,
            ObjectMapper objectMapper,
            PaymentProperties properties,
            Clock clock) {
        this.repository = repository;
        this.events = events;
        this.approvalService = approvalService;
        this.cancelService = cancelService;
        this.objectMapper = objectMapper;
        this.inquiry = properties.inquiry();
        this.cancel = properties.cancel();
        this.clock = clock;
    }

    @Transactional
    public void handle(EventEnvelope envelope) {
        String name = EventTypes.nameOf(envelope.eventType());
        if ("ApprovePayment".equals(name)) {
            approve(read(envelope, ApprovePaymentCommand.class));
        } else if ("CancelPayment".equals(name)) {
            cancel(read(envelope, CancelPaymentCommand.class));
        } else {
            log.warn("처리하지 않는 명령이다: eventType={}, eventId={}", envelope.eventType(), envelope.eventId());
        }
    }

    private void approve(ApprovePaymentCommand command) {
        // 잠그지 않고 먼저 읽는다. 없는 행에 FOR UPDATE를 걸면 갭 락이 생겨 서로 다른 주문의 INSERT가 교착한다
        String existing = repository.findPaymentIdByOrderId(command.orderId()).orElse(null);
        if (existing != null) {
            respondWithCurrentResult(lock(existing));
            return;
        }
        Payment payment = repository.saveAndFlush(Payment.request(
                command.orderId(), command.userId(), command.amount(), command.cardToken(), clock.instant()));
        String paymentId = payment.getPaymentId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                approvalService.dispatch(paymentId);
            }
        });
    }

    /**
     * [PAY-5] 환불 명령. 처리할 수 없는 명령(결제 없음, ID 불일치, 승인 없이 끝난 결제)은 PaymentCancelRejected로 응답한다. 승인 결과가 나오기 전이면 취소 요청을
     * 저장해 두고 승인으로 밝혀질 때 환불한다. PAYMENT_TIMEOUT은 오케스트레이터가 응답을 기다리지 않으므로 환불할 것이 없으면 조용히 끝낸다.
     */
    private void cancel(CancelPaymentCommand command) {
        boolean timeout = command.reason() == CancelReason.PAYMENT_TIMEOUT;
        String paymentId = repository.findPaymentIdByOrderId(command.orderId()).orElse(null);
        if (paymentId == null) {
            log.warn("결제가 없는 주문의 취소 명령이다: orderId={}, reason={}", command.orderId(), command.reason());
            if (!timeout) {
                events.cancelRejected(command.orderId(), command.paymentId(), CancelRejectReason.PAYMENT_NOT_FOUND);
            }
            return;
        }
        if (command.paymentId() != null && !command.paymentId().equals(paymentId)) {
            log.warn("결제 ID가 맞지 않는 취소 명령이다: orderId={}, paymentId={}", command.orderId(), command.paymentId());
            events.cancelRejected(command.orderId(), command.paymentId(), CancelRejectReason.PAYMENT_ID_MISMATCH);
            return;
        }
        Payment payment = lock(paymentId);
        switch (payment.getStatus()) {
            case CANCELLED -> {
                if (!timeout) {
                    events.cancelled(payment);
                }
            }
            case CANCELLING -> {
                // 다음 시도 예약은 DB에 남아 프로세스가 죽어도 스케줄러가 이어받는다. 예약이 없는 CANCELLING만 다시 시작한다
                if (payment.getNextCancelAt() == null) {
                    payment.restartCancel(clock.instant(), cancel.lease());
                    dispatchAfterCommit(paymentId);
                } else {
                    log.info("취소가 진행 중이라 재전송된 명령은 무시한다: orderId={}", payment.getOrderId());
                }
            }
            case APPROVED -> {
                payment.startCancel(command.reason(), clock.instant(), cancel.lease());
                dispatchAfterCommit(paymentId);
            }
            case CANCEL_FAILED -> log.info("취소를 긴 간격으로 재시도하고 있다: orderId={}", payment.getOrderId());
            case REQUESTED, UNKNOWN -> {
                payment.requestCancelOnApproval(command.reason(), clock.instant());
                // 조회가 끝나 버린 UNKNOWN은 다시 조회해야 승인 여부를 알 수 있다
                payment.restartInquiry(clock.instant(), inquiry.initialDelay());
                log.info("승인 결과가 없어 취소 요청을 저장했다: orderId={}, status={}", payment.getOrderId(), payment.getStatus());
            }
            case FAILED -> {
                log.warn("승인 없이 끝난 결제의 취소 명령이다: orderId={}, reason={}", payment.getOrderId(), command.reason());
                if (!timeout) {
                    events.cancelRejected(command.orderId(), command.paymentId(), CancelRejectReason.NOT_APPROVED);
                }
            }
        }
    }

    private void dispatchAfterCommit(String paymentId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cancelService.dispatch(paymentId);
            }
        });
    }

    private Payment lock(String paymentId) {
        return repository
                .findForUpdate(paymentId)
                .orElseThrow(() -> new IllegalStateException("결제를 찾을 수 없다: " + paymentId));
    }

    private void respondWithCurrentResult(Payment payment) {
        Instant now = clock.instant();
        switch (payment.getStatus()) {
            case APPROVED -> events.approved(payment);
            case FAILED -> events.failed(payment);
            case UNKNOWN -> {
                if (payment.restartInquiry(now, inquiry.initialDelay())) {
                    log.info("명령이 다시 와서 소진된 거래 조회를 처음부터 다시 한다: orderId={}", payment.getOrderId());
                } else {
                    log.info("거래 조회가 진행 중이라 재전송된 명령은 무시한다: orderId={}", payment.getOrderId());
                }
            }
            case REQUESTED -> {
                // 승인 호출이 진행 중이면 결과가 나올 때 응답한다. 오래 멈춰 있으면 호출 결과를 알 수 없으므로 조회로 확인한다
                if (payment.getCreatedAt().plus(inquiry.requestedStaleAfter()).isBefore(now)) {
                    payment.markUnknown(now, inquiry.initialDelay());
                    log.warn("승인 호출이 끝나지 않은 채 오래됐다. 거래 조회로 확인한다: orderId={}", payment.getOrderId());
                }
            }
        }
    }

    private <T> T read(EventEnvelope envelope, Class<T> type) {
        try {
            return objectMapper.treeToValue(envelope.payload(), type);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(type.getSimpleName() + " payload를 읽을 수 없다: " + envelope.eventId(), e);
        }
    }
}
