-- CANCEL_FAILED도 계속 재시도한다. 이미 멈춰 있는 행은 다시 시도 대상으로 만든다.
UPDATE payment SET next_cancel_at = UTC_TIMESTAMP(6) WHERE status = 'CANCEL_FAILED';
