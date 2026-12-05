package io.github.kanabig.curtaincall.reservation.service;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "curtaincall.inventory.scheduler.enabled=false",
            "curtaincall.order.scheduler.enabled=false",
            "curtaincall.outbox.relay.auto-start=false",
            "curtaincall.order.payment-hold-extension=0s",
            "curtaincall.order.min-hold-remaining=0s",
            "curtaincall.hold.strategy=conditional-update"
        })
class ConditionalUpdateOrderPaySeatLimitTests extends AbstractOrderPaySeatLimitTests {}
