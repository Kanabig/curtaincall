package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.reservation.dto.ResultRecordsResponse;
import io.github.kanabig.curtaincall.reservation.dto.ResultRecordsResponse.OrderRecord;
import io.github.kanabig.curtaincall.reservation.dto.ResultRecordsResponse.Transition;
import io.github.kanabig.curtaincall.reservation.dto.ResultRecordsResponse.UserHold;
import io.github.kanabig.curtaincall.reservation.entity.OrderHistoryEntry;
import io.github.kanabig.curtaincall.reservation.repository.ResultRecordRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** [RSV-12] 라운드 결과용 읽기. 예매 경로 밖에서 라운드가 끝난 뒤 부른다. */
@Service
public class ResultRecordService {

    private final ResultRecordRepository repository;
    private final HoldStatsRecorder statsRecorder;

    public ResultRecordService(ResultRecordRepository repository, HoldStatsRecorder statsRecorder) {
        this.repository = repository;
        this.statsRecorder = statsRecorder;
    }

    public ResultRecordsResponse get(long sessionId) {
        // 읽기 전용 트랜잭션 밖에서 부른다(flush는 쓴다). 이 인스턴스가 메모리에 모은 집계를 먼저 반영한다
        statsRecorder.flush();
        List<UserHold> holds =
                repository.holdStats(sessionId).stream().map(UserHold::from).toList();
        Map<String, List<Transition>> byOrder = new LinkedHashMap<>();
        Map<String, Long> owners = new LinkedHashMap<>();
        for (OrderHistoryEntry e : repository.history(sessionId)) {
            byOrder.computeIfAbsent(e.orderId(), k -> new ArrayList<>())
                    .add(new Transition(e.status(), e.occurredAt()));
            owners.put(e.orderId(), e.userId());
        }
        List<OrderRecord> orders = byOrder.entrySet().stream()
                .map(e -> new OrderRecord(e.getKey(), owners.get(e.getKey()), e.getValue()))
                .toList();
        return new ResultRecordsResponse(sessionId, holds, orders);
    }
}
