package io.github.kanabig.curtaincall.payment.service;

import io.github.kanabig.curtaincall.payment.config.PaymentProperties;
import io.github.kanabig.curtaincall.payment.repository.PaymentRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** [RND-8] 보존 기간이 지난 종결 결제를 청크 단위로 지운다. 청크마다 트랜잭션을 나눠 락을 오래 잡지 않는다. */
@Service
public class PaymentRetentionService {

    private static final Logger log = LoggerFactory.getLogger(PaymentRetentionService.class);

    private final PaymentRepository repository;
    private final PaymentProperties.Retention retention;
    private final TransactionTemplate tx;
    private final Clock clock;

    public PaymentRetentionService(
            PaymentRepository repository, PaymentProperties properties, TransactionTemplate tx, Clock clock) {
        this.repository = repository;
        this.retention = properties.retention();
        this.tx = tx;
        this.clock = clock;
    }

    /** 지운 행 수를 돌려준다. */
    public int purge() {
        Instant before = clock.instant().minus(retention.after());
        int total = 0;
        int deleted;
        do {
            Integer n = tx.execute(status -> repository.deleteTerminalBefore(before, retention.chunkSize()));
            deleted = n == null ? 0 : n;
            total += deleted;
        } while (deleted == retention.chunkSize());
        if (total > 0) {
            log.info("보존 기간이 지난 결제 기록을 지웠다: rows={}", total);
        }
        return total;
    }
}
