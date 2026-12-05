package io.github.kanabig.curtaincall.queue.service;

import io.github.kanabig.curtaincall.queue.dto.EntryRecord;
import io.github.kanabig.curtaincall.queue.repository.QueueRepository;
import java.util.List;
import org.springframework.stereotype.Service;

/** [RSV-12] 라운드 결과용 읽기. 예매 경로 밖에서 라운드가 끝난 뒤 부른다. */
@Service
public class EntryRecordService {

    private final QueueRepository repository;

    public EntryRecordService(QueueRepository repository) {
        this.repository = repository;
    }

    public List<EntryRecord> entries(long sessionId) {
        return List.copyOf(repository.entryRecords(sessionId).values());
    }
}
