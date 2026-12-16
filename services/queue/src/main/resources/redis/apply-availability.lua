-- 매진 여부를 conf에 반영한다. reservation이 회차별로 1씩 올리는 version이 더 클 때만 덮어쓰므로
-- 중복·역순으로 와도 마지막 version의 상태로 수렴한다. 회차 설정(apply-conf)의 ver와는 따로 비교한다.
-- 닫히거나 삭제된 회차에는 반영하지 않는다. conf가 없으면 회차 설정보다 매진 이벤트가 먼저 온 것일 수 있어 반영하되,
-- 끝내 설정이 오지 않는 키가 남지 않게 TTL을 둔다(설정이 오면 apply-conf가 TTL을 없앤다).
-- KEYS: conf   ARGV: soldOut(1|0), version
-- 반환: 1 반영 | 0 닫히거나 삭제된 회차이거나, 이미 반영한 것보다 오래됐거나 같은 version이라 무시
local status = redis.call('HGET', KEYS[1], 'status')
if status and status ~= 'ON_SALE' then
  return 0
end
local cur = redis.call('HGET', KEYS[1], 'soldOutVer')
if cur and tonumber(cur) >= tonumber(ARGV[2]) then
  return 0
end
-- 매진이 풀린 시각. admit.lua가 여기서부터 활동 없음 회수 시간을 다시 센다
if ARGV[1] == '0' and redis.call('HGET', KEYS[1], 'soldOut') == '1' then
  local t = redis.call('TIME')
  redis.call('HSET', KEYS[1], 'resumedAt', t[1] * 1000 + math.floor(t[2] / 1000))
end
redis.call('HSET', KEYS[1], 'soldOut', ARGV[1], 'soldOutVer', ARGV[2])
if not status then
  redis.call('PEXPIRE', KEYS[1], 604800000)
end
return 1
