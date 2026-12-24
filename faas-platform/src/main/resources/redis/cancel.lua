-- Cancels a job that has not finished. A running attempt loses its ownership, and its worker
-- notices at the next renewal and stops the container.   ARGV: job id, seconds to keep
local key = 'faas:job:' .. ARGV[1]
local job = redis.call('HMGET', key, 'status', 'entry', 'kind', 'function', 'version')
if not job[1] then return 'UNKNOWN' end
if job[1] ~= 'QUEUED' and job[1] ~= 'RUNNING' then return job[1] end
local t = redis.call('TIME')
redis.call('HSET', key, 'status', 'CANCELLED', 'finishedAt', t[1] * 1000 + math.floor(t[2] / 1000))
if job[3] == 'BUILD' then
  local built = 'faas:function:' .. job[4] .. ':' .. job[5]
  if redis.call('EXISTS', built) == 1 then
    redis.call('HSET', built, 'status', 'FAILED', 'error', 'The build was cancelled')
  end
end
redis.call('EXPIRE', key, ARGV[2])
redis.call('XACK', 'faas:queue', 'workers', job[2])
redis.call('XDEL', 'faas:queue', job[2])
redis.call('HINCRBY', 'faas:totals', 'CANCELLED', 1)
return 'CANCELLED'
