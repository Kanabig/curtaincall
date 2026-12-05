package io.github.kanabig.curtaincall.payment.scheduler;

import io.github.kanabig.curtaincall.payment.service.PaymentRetentionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** [RND-8] 보존 기간이 지난 종결 결제를 주기적으로 지운다. */
@Component
@ConditionalOnProperty(prefix = "payment.retention", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PaymentRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(PaymentRetentionScheduler.class);

    private final PaymentRetentionService service;

    public PaymentRetentionScheduler(PaymentRetentionService service) {
        this.service = service;
    }

    @Scheduled(
            initialDelayString = "${payment.retention.interval:10m}",
            fixedDelayString = "${payment.retention.interval:10m}")
    void run() {
        try {
            service.purge();
        } catch (RuntimeException e) {
            log.error("결제 기록 정리에 실패했다", e);
        }
    }
}
