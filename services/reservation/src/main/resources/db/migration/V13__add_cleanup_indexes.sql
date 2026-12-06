-- 끝난 회차 정리(RND-8). 회차 단위 청크 삭제와 진행 중 주문 확인이 풀스캔이 되지 않게 session_id 인덱스를 둔다.
-- DELETING은 정리 대기 상태이고 next_attempt_at이 다음 시도 시각이다(기존 idx_session_stock_due가 그대로 쓰인다).
CREATE INDEX idx_orders_session ON orders (session_id, status);
CREATE INDEX idx_reservation_session ON reservation (session_id, status);
CREATE INDEX idx_quota_session ON user_session_quota (session_id);
