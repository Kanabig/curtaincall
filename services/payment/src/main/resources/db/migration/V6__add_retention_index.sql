-- 보존 기간이 지난 종결 결제 정리(RND-8)가 풀스캔이 되지 않게 한다.
CREATE INDEX idx_payment_status_updated ON payment (status, updated_at);
