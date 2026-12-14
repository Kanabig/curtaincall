-- 회차 이벤트를 conf에 반영한다. 이벤트에 실린 값으로 덮어쓰므로 같은 이벤트를 여러 번 적용해도 결과가 같다.
-- 이미 반영한 것보다 오래된 설정 이벤트(ver 비교)는 버린다. 닫기·삭제는 ver와 상관없이 항상 반영하고,
-- 저장하는 ver는 지금까지 본 가장 큰 값으로 둔다. 닫기·삭제는 되돌릴 수 없어서, 닫히거나 삭제된 회차에 온 설정 이벤트는 무시하고
-- 삭제된 회차에 온 닫기도 무시한다(DLT 재처리로 삭제 뒤에 닫기가 올 수 있다).
-- 닫기는 대기열과 입장 슬롯·활동 기록을 지운다. 결과 조회에 쓰는 log와 seq는 남긴다. active에서 빠진 사용자의 입장 토큰은 gateway가 거절한다.
-- 닫기 이벤트에 전체 값(saleOpenAtMs > 0)이 실려 오고 conf에 값이 아직 없으면(compaction으로 닫기 이벤트만 남은 회차) 그 값으로 conf를 채운다.
-- KEYS: conf, open, waiting, seen, seq, active, activity, log
-- ARGV: sessionId, type(UPSERT|CLOSE|DELETE), ver(이벤트 발생 시각 ms), saleOpenAtMs, admissionPerSecond, maxActiveUsers
-- 반환: 1 반영 | 0 오래됐거나 이미 닫히거나 삭제된 회차라 무시
local kind = ARGV[2]
local cur = redis.call('HGET', KEYS[1], 'ver')
local ver = ARGV[3]
if cur and tonumber(cur) > tonumber(ver) then
  if kind == 'UPSERT' then
    return 0
  end
  ver = cur
end
local status = redis.call('HGET', KEYS[1], 'status')
if kind == 'UPSERT' then
  -- SUSPENDED는 이전 버전이 남긴 값이다. 닫힘과 같게 본다
  if status == 'CLOSING' or status == 'SUSPENDED' or status == 'DELETED' then
    return 0
  end
  status = 'ON_SALE'
  redis.call('HSET', KEYS[1], 'saleOpenAt', ARGV[4], 'admissionPerSecond', ARGV[5],
    'maxActiveUsers', ARGV[6], 'status', status, 'ver', ver)
  -- 매진 이벤트가 먼저 만든 conf에는 TTL이 있다
  redis.call('PERSIST', KEYS[1])
elseif kind == 'CLOSE' then
  if status == 'DELETED' then
    return 0
  end
  status = 'CLOSING'
  if tonumber(ARGV[4]) > 0 and redis.call('HEXISTS', KEYS[1], 'saleOpenAt') == 0 then
    redis.call('HSET', KEYS[1], 'saleOpenAt', ARGV[4], 'admissionPerSecond', ARGV[5], 'maxActiveUsers', ARGV[6])
  end
  redis.call('HSET', KEYS[1], 'status', status, 'ver', ver)
  redis.call('DEL', KEYS[3], KEYS[4], KEYS[6], KEYS[7])
  -- 삭제 이벤트가 오지 않거나 conf가 만료된 뒤 닫기를 다시 처리해도 키가 영구히 남지 않게 한다
  redis.call('PEXPIRE', KEYS[1], 604800000)
  redis.call('PEXPIRE', KEYS[5], 604800000)
else
  status = 'DELETED'
  redis.call('HSET', KEYS[1], 'status', status, 'ver', ver)
  redis.call('DEL', KEYS[3], KEYS[4], KEYS[5], KEYS[6], KEYS[7], KEYS[8])
  -- conf는 늦게 온 설정 이벤트를 막는 표식이다. 끝난 라운드마다 하나씩 쌓이지 않게 7일 뒤 만료시킨다.
  -- 7일보다 줄이지 않는다. DLT 메시지(토픽 보존 기본 7일)는 원 토픽 끝에 다시 넣으므로, 표식이 먼저 만료되면 삭제 전의
  -- Created·Updated가 삭제된 회차를 ON_SALE로 되살린다. 줄여도 아끼는 것은 회차당 1키다. event.session은 compaction만 써서 상관없다
  redis.call('PEXPIRE', KEYS[1], 604800000)
end
if status == 'ON_SALE' then
  redis.call('SADD', KEYS[2], ARGV[1])
else
  redis.call('SREM', KEYS[2], ARGV[1])
end
return 1
