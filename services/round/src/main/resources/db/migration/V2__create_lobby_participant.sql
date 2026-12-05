-- 대기실 참가자. 사용자당 한 행이라 같은 사용자가 여러 번 참가해도 한 번만 센다.
-- last_seen_at이 참가 확인 만료 안에 있으면 참가 중이다. 시각은 DB 시각으로 쓴다.
CREATE TABLE lobby_participant (
    user_id      BIGINT      NOT NULL,
    joined_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id),
    KEY idx_lobby_participant_last_seen (last_seen_at)
);
