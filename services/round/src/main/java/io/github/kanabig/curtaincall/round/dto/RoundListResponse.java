package io.github.kanabig.curtaincall.round.dto;

import io.github.kanabig.curtaincall.round.domain.Scale;
import java.time.Instant;
import java.util.List;

/**
 * 입장 전에 보는 규모별 라운드 목록. 로그인 없이 부르므로 사용자 식별 정보를 담지 않는다.
 *
 * @param serverTime 응답을 만든 서버 시각
 */
public record RoundListResponse(Instant serverTime, List<Item> rounds) {

    /**
     * @param phase IDLE(열린 라운드 없음, 참가자가 오면 대기실이 열린다), WAITING(오픈 전), RUNNING(오픈~취소표 구간), ENDED(결과 단계)
     * @param opensInSeconds 오픈까지 남은 초. 대기 단계가 아니면 null이다
     * @param participants 지금 대기실에 있는 사람 수
     * @param bots 봇 수. IDLE이면 0이다
     */
    public record Item(Scale scale, String phase, Long opensInSeconds, int participants, int bots, int seats) {}
}
