-- 끝난 라운드의 회차를 지운 시각(RND-8). 지운 뒤에도 라운드 행과 결과는 남는다.
ALTER TABLE round
    ADD COLUMN session_cleaned_at DATETIME(6) NULL;
