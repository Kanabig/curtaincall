package io.github.kanabig.curtaincall.demobot.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.demobot.dto.Applied;
import io.github.kanabig.curtaincall.demobot.dto.Reaction;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** [PRA-2] 매진 판정. 팔린 좌석이 전체에 이르면 처음 본 시각이 매진 시각이다. */
class PracticeRunTests {

    private PracticeRun run(Instant openAt) {
        PracticeRun run = new PracticeRun("p", 1, openAt, new Applied(50, 5, Reaction.FAST));
        run.seats = List.of(new SeatInfo(1, 0), new SeatInfo(2, 0), new SeatInfo(3, 1));
        return run;
    }

    @Test
    @DisplayName("전체 좌석이 팔렸다고 처음 본 시각이 매진 시각이고, 이후 조회로 바뀌지 않는다")
    void soldOutAtFirstFullObservation() {
        Instant openAt = Instant.parse("2026-12-05T00:00:00Z");
        PracticeRun run = run(openAt);

        run.markSoldOutIfFull(2, openAt.toEpochMilli() + 1_000);
        assertThat(run.snapshot(openAt.plusSeconds(2)).soldOut()).isFalse();

        run.markSoldOutIfFull(3, openAt.toEpochMilli() + 3_000);
        run.markSoldOutIfFull(3, openAt.toEpochMilli() + 9_000);
        var snapshot = run.snapshot(openAt.plusSeconds(10));
        assertThat(snapshot.soldOut()).isTrue();
        assertThat(snapshot.soldOutAfterMs()).isEqualTo(3_000);
    }
}
