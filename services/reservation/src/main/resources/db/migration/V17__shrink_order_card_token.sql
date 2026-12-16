-- payment.card_token과 길이를 맞춘다. 64자를 넘는 행이 있으면 strict 모드에서 ALTER가 실패한다(값을 자르지 않는다).
ALTER TABLE orders MODIFY card_token VARCHAR(64) NULL;
