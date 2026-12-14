-- 회차 생명주기(ON_SALE → CLOSING → CLOSED → DELETED)와 생성 멱등 키.
ALTER TABLE session
    ADD COLUMN lifecycle       VARCHAR(10) NOT NULL DEFAULT 'ON_SALE',
    ADD COLUMN closing_version INT         NOT NULL DEFAULT 0,
    ADD COLUMN client_key      CHAR(36)    NULL,
    ADD COLUMN request_hash    CHAR(64)    NULL,
    ADD CONSTRAINT uk_session_client_key UNIQUE (client_key);

-- 이미 중지한 회차는 확인을 받을 닫기 이벤트가 없으므로 바로 CLOSED다
UPDATE session SET lifecycle = 'CLOSED' WHERE suspended;

ALTER TABLE session DROP COLUMN suspended;
