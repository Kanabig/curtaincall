-- 라운드 상태 머신. 전이는 `UPDATE ... WHERE id = ? AND phase = ?`로만 한다.
-- active_slot은 끝나지 않은 라운드에만 1을 두고 끝나면 NULL로 바꾼다. 유니크 제약이 동시에 한 라운드만 허용한다.
CREATE TABLE round (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    phase         VARCHAR(16) NOT NULL,
    phase_ends_at DATETIME(6) NOT NULL,
    sale_open_at  DATETIME(6) NOT NULL,
    session_id    BIGINT      NULL,
    outcome       VARCHAR(16) NULL,
    active_slot   TINYINT     NULL DEFAULT 1,
    created_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ended_at      DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_round_active_slot (active_slot)
);
