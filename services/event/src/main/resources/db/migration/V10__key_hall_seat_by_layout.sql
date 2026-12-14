-- 배치 키를 공연장 ID에서 layout_key로 일반화한다. 좌석 템플릿은 'SMALL@1' 같은 키를 쓰고, 공연장 배치는 키가 공연장 ID(mt13id)인 채로 남는다.
-- 좌석 ID는 배치 안 번호(1부터, y 다음 x 순서)라 유일한 범위가 배치 하나다. 이미 만든 좌석의 ID는 그대로 둔다.
ALTER TABLE hall_layout
    CHANGE COLUMN mt13id layout_key VARCHAR(30) NOT NULL;

-- grade는 템플릿 좌석만 채운다. NULL이면 배치도를 만들 때 회차 가격표와 depth로 정한다(공연장 배치).
ALTER TABLE hall_seat
    CHANGE COLUMN mt13id layout_key VARCHAR(30) NOT NULL,
    MODIFY COLUMN seat_id BIGINT NOT NULL,
    ADD COLUMN grade VARCHAR(10) NULL,
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (layout_key, seat_id);
