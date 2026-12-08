-- 대기열 진입. 상태 확인 + 동시 대기자 상한 + 순번 발급 + ZADD 를 한 번에 처리해요.
-- KEYS[1] queue:{id}:meta   KEYS[2] queue:{id}:waiting   KEYS[3] queue:{id}:seq
-- ARGV[1] 대기자 UUID
-- 반환: 1 이상 = 발급된 순번, -1 = 큐 없음, -2 = 지금은 진입 불가(ACTIVE 아님), -3 = 동시 대기자 상한 초과
local status = redis.call('HGET', KEYS[1], 'status')
if not status then
  return -1
end
if status ~= 'ACTIVE' then
  return -2
end
local max = tonumber(redis.call('HGET', KEYS[1], 'maxWaiting') or '0')
if max and max > 0 and redis.call('ZCARD', KEYS[2]) >= max then
  return -3
end
-- 서버 시계 대신 Redis 카운터로 순서를 매겨요. 큐 서버가 여러 대여도 시계 차이에 흔들리지 않아요.
local seq = redis.call('INCR', KEYS[3])
redis.call('ZADD', KEYS[2], seq, ARGV[1])
return seq
