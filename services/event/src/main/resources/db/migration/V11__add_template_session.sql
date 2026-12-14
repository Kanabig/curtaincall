-- 좌석 템플릿으로 만든 회차는 공연이 없고 layout_key를 가진다. 공연 회차는 그대로다.
ALTER TABLE session
    MODIFY COLUMN performance_id BIGINT NULL,
    ADD COLUMN layout_key VARCHAR(30) NULL,
    ADD CONSTRAINT fk_session_layout FOREIGN KEY (layout_key) REFERENCES hall_layout (layout_key),
    ADD CONSTRAINT ck_session_source CHECK ((performance_id IS NULL) <> (layout_key IS NULL));
