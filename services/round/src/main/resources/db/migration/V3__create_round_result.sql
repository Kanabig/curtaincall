-- 라운드 결과(RND-7). 라운드 행이 정리돼도 남아야 하므로 round를 참조하지 않는다.

-- 매진 단계로 넘어간 서버 시각. 오픈부터 매진까지의 시간을 재시작과 무관하게 계산한다.
ALTER TABLE round
    ADD COLUMN sold_out_at     DATETIME(6) NULL,
    ADD COLUMN collect_attempts INT        NOT NULL DEFAULT 0,
    ADD COLUMN reaction_profile VARCHAR(80) NULL;

-- 봇 계정. 로그인에 성공한 봇의 user_id를 남겨, 결과 집계 때 사용자와 봇을 가른다.
CREATE TABLE bot_account (
    user_id    BIGINT      NOT NULL PRIMARY KEY,
    bot_no     INT         NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);

CREATE TABLE round_summary (
    round_id         BIGINT      NOT NULL PRIMARY KEY,
    session_id       BIGINT      NOT NULL,
    outcome          VARCHAR(16) NOT NULL,
    sale_open_at     DATETIME(6) NOT NULL,
    sold_out_millis  BIGINT      NULL,
    user_count       INT         NOT NULL,
    bot_count        INT         NOT NULL,
    confirmed_count  INT         NOT NULL,
    refunded_count   INT         NOT NULL,
    cancelled_count  INT         NOT NULL,
    missed_count     INT         NOT NULL,
    reaction_json    TEXT        NOT NULL,
    top_json         TEXT        NOT NULL,
    collected_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);

-- 사용자(봇 제외) 한 명의 결과. 봇은 요약의 집계와 상위 목록에만 들어간다.
CREATE TABLE round_result (
    round_id         BIGINT      NOT NULL,
    user_id          BIGINT      NOT NULL,
    participant_no   INT         NOT NULL,
    outcome          VARCHAR(16) NOT NULL,
    queue_position   BIGINT      NULL,
    entered_at       DATETIME(6) NULL,
    admitted_at      DATETIME(6) NULL,
    first_attempt_at DATETIME(6) NULL,
    first_hold_at    DATETIME(6) NULL,
    hold_attempts    INT         NOT NULL,
    hold_conflicts   INT         NOT NULL,
    payment_millis   BIGINT      NULL,
    history_json     TEXT        NOT NULL,
    PRIMARY KEY (round_id, user_id)
);
