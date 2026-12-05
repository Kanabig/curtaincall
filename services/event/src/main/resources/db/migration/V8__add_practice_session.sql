-- 연습 회차(PRA-1). practice_owner_id가 있으면 연습 회차이고, 공개 목록·검색·공연 상세의 회차 목록에서 빠진다.
-- seat_limit은 그 회차가 쓰는 좌석 수다. 배치(hall_seat)는 공연장 것을 그대로 쓰고 앞쪽 seat_limit석만 배치도에 싣는다.
-- 사용자당 연습 회차는 하나라 소유자에 유니크 키를 둔다(일반 회차는 NULL이라 겹치지 않는다).
ALTER TABLE session
    ADD COLUMN practice_owner_id   BIGINT      NULL,
    ADD COLUMN practice_expires_at DATETIME(6) NULL,
    ADD COLUMN seat_limit          INT         NULL,
    ADD CONSTRAINT uk_session_practice_owner UNIQUE (practice_owner_id),
    ADD INDEX idx_session_practice_expires (practice_expires_at);
