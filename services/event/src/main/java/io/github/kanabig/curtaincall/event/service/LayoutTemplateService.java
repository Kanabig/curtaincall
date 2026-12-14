package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.event.config.LayoutProperties;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Template;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository.SeatRow;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 설정의 좌석 템플릿을 기동 때 저장한다. 없으면 만들고, 있으면 저장한 좌석과 정의가 같은지 본다. 다르면 버전을 올리지 않고 정의를 바꾼 것이므로 기동을 실패시킨다. 요청을 받기 전에
 * 끝나야 해서 {@link SmartInitializingSingleton}이다.
 */
@Service
public class LayoutTemplateService implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(LayoutTemplateService.class);

    private final LayoutProperties properties;
    private final LayoutTemplateBuilder builder;
    private final HallSeatRepository seats;
    private final Clock clock;
    private final TransactionTemplate tx;

    public LayoutTemplateService(
            LayoutProperties properties,
            LayoutTemplateBuilder builder,
            HallSeatRepository seats,
            Clock clock,
            TransactionTemplate tx) {
        this.properties = properties;
        this.builder = builder;
        this.seats = seats;
        this.clock = clock;
        this.tx = tx;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Set<String> keys = new HashSet<>();
        for (Template template : properties.templates()) {
            if (!keys.add(template.key())) {
                throw new IllegalStateException("좌석 템플릿 키가 겹친다: " + template.key());
            }
            ensure(template);
        }
    }

    public void ensure(Template template) {
        List<SeatRow> defined = builder.build(template);
        tx.executeWithoutResult(status -> {
            if (seats.insertLayout(template.key(), defined.size(), clock.instant())) {
                seats.insertSeats(template.key(), defined);
                log.info("좌석 템플릿을 만들었다 key={} seats={}", template.key(), defined.size());
            } else if (!seats.findSeatRowsLatest(template.key()).equals(defined)) {
                throw new IllegalStateException("저장한 좌석 템플릿과 설정이 다르다. 정의를 바꿨으면 키의 버전을 올려야 한다 key=" + template.key());
            }
        });
    }
}
