-- 순번 조회.
-- KEYS[1] queue:{id}:meta   KEYS[2] queue:{id}:waiting   KEYS[3] queue:{id}:admitted
-- ARGV[1] 대기자 UUID
-- 반환: 0 이상 = 순번(0부터), -1 = 대기열에 없음, -2 = 이미 입장함, -3 = 큐 없음
if redis.call('EXISTS', KEYS[1]) == 0 then
  return -3
end
local rank = redis.call('ZRANK', KEYS[2], ARGV[1])
if rank then
  return rank
end
local expireAt = redis.call('ZSCORE', KEYS[3], ARGV[1])
if expireAt then
  local t = redis.call('TIME')
  local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
  if tonumber(expireAt) > now then
    return -2
  end
end
return -1
