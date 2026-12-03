-- 판매 중지(ADM-3)된 회차는 새 점유를 거절한다. 재개가 없어 한 번 TRUE가 되면 되돌리지 않는다. 재고 생성 상태(status)와는 별개다.
ALTER TABLE session_stock
    ADD COLUMN suspended BOOLEAN NOT NULL DEFAULT FALSE;
