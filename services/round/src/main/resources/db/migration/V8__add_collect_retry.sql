-- 첫 집계에 실패한 라운드를 다시 조회할 시각. NULL이면 바로 조회한다.
ALTER TABLE round
    ADD COLUMN collect_retry_at DATETIME(6) NULL;
