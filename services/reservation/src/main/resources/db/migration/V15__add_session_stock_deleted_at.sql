-- 삭제된 회차의 마커(status = 'DELETED')를 언제까지 둘지 정하는 기준 시각. 이미 있는 마커는 정리 시도 시각을 근사값으로 쓴다
ALTER TABLE session_stock
    ADD COLUMN deleted_at DATETIME(6) NULL,
    ADD INDEX idx_session_stock_deleted (status, deleted_at);

UPDATE session_stock SET deleted_at = next_attempt_at WHERE status = 'DELETED';
