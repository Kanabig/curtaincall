-- 크기별 라운드. 끝나지 않은 라운드는 크기마다 하나다.
ALTER TABLE round
    ADD COLUMN scale VARCHAR(8) NOT NULL DEFAULT 'SMALL',
    DROP INDEX uk_round_active_slot,
    ADD UNIQUE KEY uk_round_active_slot (scale, active_slot);

ALTER TABLE round_summary
    ADD COLUMN scale VARCHAR(8) NOT NULL DEFAULT 'SMALL';

-- 대기실 참가는 크기마다 따로다.
ALTER TABLE lobby_participant
    ADD COLUMN scale VARCHAR(8) NOT NULL DEFAULT 'SMALL',
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (user_id, scale);
