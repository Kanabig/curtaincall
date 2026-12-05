-- 결과 조회용 기록(RSV-12). 예매 경로의 판단에는 쓰지 않는다.

-- 주문 상태 전이 이력. status는 주문 상태이고, 사용자 취소는 예매 상태(CANCEL_REQUESTED, CANCELLED)를 같은 열에 남긴다.
CREATE TABLE order_status_history (
    id          BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id    VARCHAR(40) NOT NULL,
    user_id     BIGINT      NOT NULL,
    session_id  BIGINT      NOT NULL,
    status      VARCHAR(20) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    INDEX idx_history_order (order_id, id),
    INDEX idx_history_session (session_id, order_id)
);

-- 사용자별 점유 시도 집계. 점유 경로에서는 메모리에 모았다가 주기적으로 한 번에 더한다.
CREATE TABLE user_hold_stats (
    session_id       BIGINT      NOT NULL,
    user_id          BIGINT      NOT NULL,
    attempts         INT         NOT NULL DEFAULT 0,
    successes        INT         NOT NULL DEFAULT 0,
    conflicts        INT         NOT NULL DEFAULT 0,
    limit_exceeded   INT         NOT NULL DEFAULT 0,
    first_attempt_at DATETIME(6) NOT NULL,
    first_success_at DATETIME(6) NULL,
    PRIMARY KEY (session_id, user_id)
);
