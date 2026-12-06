-- 정리가 진행 중 주문 때문에 미룬 횟수. 기준을 넘으면 warn 로그와 지표로 알린다.
ALTER TABLE session_stock ADD COLUMN cleanup_postponed INT NOT NULL DEFAULT 0;
