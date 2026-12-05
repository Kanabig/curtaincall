-- 게스트(USR-5)는 이메일·비밀번호가 없다. UNIQUE 제약은 NULL을 여러 개 허용한다
ALTER TABLE users
    MODIFY email VARCHAR(254) NULL,
    MODIFY password_hash VARCHAR(60) NULL,
    ADD COLUMN last_active_at DATETIME(6) NULL,
    -- 정리 배치가 비활성 게스트를 찾는 조건
    ADD INDEX idx_users_role_activity (role, last_active_at);
