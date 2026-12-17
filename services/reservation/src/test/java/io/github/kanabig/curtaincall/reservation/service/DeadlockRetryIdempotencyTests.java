package io.github.kanabig.curtaincall.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import io.github.kanabig.curtaincall.reservation.OrderIntegrationTest;
import io.github.kanabig.curtaincall.reservation.repository.OrderRepository;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** 쓰기까지 마친 트랜잭션이 교착으로 롤백돼 다시 실행돼도 결과는 한 번만 남는다. */
@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false"
        })
// 스파이 때문에 따로 뜨는 컨텍스트의 커넥션 풀을 남기지 않는다
@DirtiesContext
class DeadlockRetryIdempotencyTests extends OrderIntegrationTest {

    @MockitoSpyBean
    private OrderRepository orderRepository;

    @MockitoSpyBean
    private OrderEvents orderEvents;

    @Test
    void retriedOrderCreationAndPaymentTakeEffectOnce() {
        String holdId = hold(USER, 1L).holdId();
        doAnswer(deadlockTwice()).when(orderRepository).insert(any());
        String key = key();

        String orderId = orderService.createOrder(USER, SESSION, key, holdId).orderId();

        assertThat(orderService.createOrder(USER, SESSION, key, holdId).orderId())
                .isEqualTo(orderId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class))
                .isEqualTo(1);

        doAnswer(deadlockTwice()).when(orderEvents).approvePayment(any());
        orderService.startPayment(USER, SESSION, orderId, key(), "tok_approve");

        assertThat(status(orderId)).isEqualTo("PAYMENT_REQUESTED");
        assertThat(outboxTypes(orderId)).containsExactly("ApprovePayment");
    }

    /** 실제 쓰기를 한 뒤에 교착을 던진다. */
    private static Answer<Object> deadlockTwice() {
        AtomicInteger calls = new AtomicInteger();
        return (InvocationOnMock invocation) -> {
            Object result = invocation.callRealMethod();
            if (calls.incrementAndGet() <= 2) {
                throw new CannotAcquireLockException("deadlock", new SQLException("deadlock", "40001", 1213));
            }
            return result;
        };
    }
}
