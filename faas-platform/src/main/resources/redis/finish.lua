-- Records a result, only for the attempt that owns the job. A late worker gets 0 and changes nothing.
-- ARGV: job id, entry, attempt, seconds to keep, status, then field, value, field, value...
local key = 'faas:job:' .. ARGV[1]
local owner = redis.call('HMGET', key, 'status', 'attempts', 'entry', 'kind', 'function', 'version')
-- A job that was given back gets a new entry but the same attempt number, so check both.
if owner[1] ~= 'RUNNING' or owner[2] ~= ARGV[3] or owner[3] ~= ARGV[2] then return 0 end
local t = redis.call('TIME')
redis.call('HSET', key, 'status', ARGV[5], 'finishedAt', t[1] * 1000 + math.floor(t[2] / 1000), unpack(ARGV, 6))
if owner[4] == 'BUILD' then
  local fn = 'faas:function:' .. owner[5]
  local built = fn .. ':' .. owner[6]
  -- The function may have been deleted while this was building.
  if redis.call('EXISTS', built) == 1 then
    local result = redis.call('HMGET', key, 'output', 'error')
    if ARGV[5] == 'COMPLETED' then
      redis.call('HSET', built, 'status', 'READY', 'classes', result[1])
      if tonumber(redis.call('HGET', fn, 'active') or '0') < tonumber(owner[6]) then
        redis.call('HSET', fn, 'active', owner[6])
      end
    else
      redis.call('HSET', built, 'status', 'FAILED', 'error', result[2] or ARGV[5])
    end
  end
  redis.call('HDEL', key, 'output')
end
redis.call('EXPIRE', key, ARGV[4])
redis.call('XACK', 'faas:queue', 'workers', ARGV[2])
redis.call('XDEL', 'faas:queue', ARGV[2])
redis.call('HINCRBY', 'faas:totals', ARGV[5], 1)
return 1
