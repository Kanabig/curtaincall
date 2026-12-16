-- 집계 때 결제 중이던 참가자 수와 다시 모을 시각. recollect_at이 NULL이면 더 모으지 않는다.
ALTER TABLE round_summary
    ADD COLUMN in_progress_count INT         NOT NULL DEFAULT 0,
    ADD COLUMN recollect_at      DATETIME(6) NULL;
