-- 입장(consume). 앞에서부터 꺼내고, 꺼낸 사용자를 "입장 완료" 로 기록하고, 입장 이벤트를 아웃박스에 남기는 것까지 한 번에 처리해요.
-- 아웃박스 기록이 꺼내기와 같은 스크립트 안에 있어서 "입장은 됐는데 이벤트는 없는" 상태가 생기지 않아요.
-- (Kafka 로 보내는 건 나중에 AdmissionOutboxRelay 가 하고, 보낸 것만 지워요)
-- KEYS[1] queue:{id}:meta   KEYS[2] queue:{id}:waiting   KEYS[3] queue:{id}:admitted   KEYS[4] queue:{id}:outbox
-- ARGV[1] 꺼낼 인원   ARGV[2] 입장 상태를 유지할 시간(ms)   ARGV[3] tenantId (모르면 빈 문자열)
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
  redis.call('XADD', KEYS[4], '*', 'type', 'CONSUME_QUEUE', 'userId', popped[i], 'tenantId', ARGV[3], 'at', tostring(now))
  result[#result + 1] = popped[i]
end
return result
