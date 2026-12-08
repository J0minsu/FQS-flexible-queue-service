-- 입장(consume). 앞에서부터 꺼내고, 꺼낸 사용자를 "입장 완료" 로 기록하는 것까지 한 번에 처리해요.
-- KEYS[1] queue:{id}:meta   KEYS[2] queue:{id}:waiting   KEYS[3] queue:{id}:admitted
-- ARGV[1] 꺼낼 인원   ARGV[2] 입장 상태를 유지할 시간(ms)
-- 반환: { 'OK', uuid1, uuid2, ... } | { 'NOT_FOUND' } | { 'NOT_CONSUMABLE' }
local status = redis.call('HGET', KEYS[1], 'status')
if not status then
  return { 'NOT_FOUND' }
end
if status ~= 'ACTIVE' and status ~= 'CLOSING' then
  return { 'NOT_CONSUMABLE' }
end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now)

local popped = redis.call('ZPOPMIN', KEYS[2], tonumber(ARGV[1]))
local result = { 'OK' }
local expireAt = now + tonumber(ARGV[2])
for i = 1, #popped, 2 do
  redis.call('ZADD', KEYS[3], expireAt, popped[i])
  result[#result + 1] = popped[i]
end
return result
