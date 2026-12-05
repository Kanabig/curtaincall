package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.round.dto.MyResultResponse;
import io.github.kanabig.curtaincall.round.dto.RoundSummaryResponse;
import io.github.kanabig.curtaincall.round.error.RoundErrorCode;
import io.github.kanabig.curtaincall.round.repository.ResultRepository;
import org.springframework.stereotype.Service;

/** [RND-7] 저장된 라운드 결과 조회. 내 결과는 요청한 사용자의 행만 읽으므로 다른 사람의 결과는 없는 것과 같다. */
@Service
public class RoundResultService {

    private final ResultRepository results;

    public RoundResultService(ResultRepository results) {
        this.results = results;
    }

    public MyResultResponse mine(long roundId, long userId) {
        return results.findResult(roundId, userId)
                .map(MyResultResponse::from)
                .orElseThrow(() -> new BusinessException(RoundErrorCode.ROUND_RESULT_NOT_FOUND));
    }

    public RoundSummaryResponse summary(long roundId, long viewerId) {
        return results.findSummary(roundId)
                .map(s -> RoundSummaryResponse.from(s, viewerId))
                .orElseThrow(() -> new BusinessException(RoundErrorCode.ROUND_RESULT_NOT_FOUND));
    }
}
