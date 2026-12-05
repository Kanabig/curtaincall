-- 결제가 진행 중인 점유 좌석 표시. 점유가 만료돼도 1인 한도 계산(countOwned)에 계속 포함된다.
-- 다른 사용자의 점유 UPDATE는 이 표시를 보지 않고(만료된 좌석은 가져갈 수 있다), 가져가면 표시를 지운다.
ALTER TABLE seat_inventory
    ADD COLUMN pay_locked BOOLEAN NOT NULL DEFAULT FALSE;
