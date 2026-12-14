-- 닫힌 회차는 status가 CLOSING(진행 중 일이 남음) 또는 CLOSED(남은 일 없음)다. closing_version은 SessionClosing이 실어 온 값이고 SessionSettled에 그대로 싣는다.
ALTER TABLE session_stock
    ADD COLUMN closing_version BIGINT NULL,
    ADD COLUMN closing_at DATETIME(6) NULL;

UPDATE session_stock SET status = 'CLOSING', closing_at = CURRENT_TIMESTAMP(6) WHERE status = 'READY' AND suspended = TRUE;
