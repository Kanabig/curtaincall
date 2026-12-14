package io.github.kanabig.curtaincall.reservation.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.reservation.error.ReservationErrorCode;
import io.github.kanabig.curtaincall.reservation.repository.SessionCloseRepository;
import io.github.kanabig.curtaincall.reservation.repository.SessionCloseRepository.SessionState;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 새 일을 만드는 쓰기(점유, 주문 생성, 결제 시작, 예매 취소)가 닫힌 회차에서 커밋되지 않게 막는다. 트랜잭션 안에서 다른 행보다 먼저 부른다(잠금 순서: 회차 → 주문 → 한도 → 좌석).
 * 진행 중인 일을 끝내는 경로(결제 응답, 재전송, 주문 만료, 점유 해제)는 부르지 않는다. 잠금 읽기라 RR 읽기 뷰를 만들지 않는다.
 */
@Component
public class SessionFence {

    private final SessionCloseRepository repository;

    public SessionFence(SessionCloseRepository repository) {
        this.repository = repository;
    }

    /** 잠근 시점의 회차 상태. 회차 행의 공유 락은 트랜잭션이 끝날 때까지 남으므로 판정은 나중에 해도 된다. */
    public record Gate(Optional<SessionState> state) {

        public boolean open() {
            return state.filter(s -> "READY".equals(s.status()) && !s.suspended())
                    .isPresent();
        }

        /** 재고가 준비됐고 닫히지 않은 회차가 아니면 {@code SESSION_NOT_ON_SALE}. */
        public void requireOpen() {
            if (!open()) {
                boolean closed = state.filter(SessionState::suspended).isPresent();
                throw new BusinessException(
                        ReservationErrorCode.SESSION_NOT_ON_SALE, closed ? "판매가 끝난 회차다" : "회차 재고가 아직 준비되지 않았다");
            }
        }
    }

    /** 회차 행을 잠근다. 다른 오류를 먼저 돌려줘야 하는 경로는 판정을 미룬다. */
    public Gate lock(long sessionId) {
        return new Gate(repository.lockShared(sessionId));
    }

    public void requireOpen(long sessionId) {
        lock(sessionId).requireOpen();
    }
}
