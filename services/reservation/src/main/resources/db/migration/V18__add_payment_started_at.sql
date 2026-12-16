-- 결제 시작 시각. 승인 응답을 포기하는 기준이다. 진행 중인 주문은 배포 시각부터 센다.
ALTER TABLE orders ADD COLUMN payment_started_at DATETIME(6) NULL;

UPDATE orders SET payment_started_at = UTC_TIMESTAMP(6) WHERE status = 'PAYMENT_REQUESTED';

-- 환불 응답이 없는 주문과 예매도 CancelPayment를 다시 보내야 하므로 재전송 대상으로 만든다.
UPDATE orders SET next_resend_at = UTC_TIMESTAMP(6) WHERE status = 'REFUNDING';

UPDATE orders o JOIN reservation r ON r.order_id = o.order_id
SET o.next_resend_at = UTC_TIMESTAMP(6)
WHERE r.status = 'CANCEL_REQUESTED';
