-- 회차 생성 요청의 Idempotency-Key. 요청 전에 저장해 두고, 응답을 잃어도 이 값으로 회차를 다시 찾는다.
ALTER TABLE round
    ADD COLUMN session_key CHAR(36) NULL;
