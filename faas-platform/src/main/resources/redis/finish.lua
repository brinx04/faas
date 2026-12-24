-- Records a result, only for the attempt that owns the job. A late worker gets 0 and changes nothing.
-- ARGV: job id, entry, attempt, status, then field, value, field, value...
local key = 'faas:job:' .. ARGV[1]
local owner = redis.call('HMGET', key, 'status', 'attempts', 'entry', 'kind', 'owner', 'function', 'version')
-- A job that was given back gets a new entry but the same attempt number, so check both.
if owner[1] ~= 'RUNNING' or owner[2] ~= ARGV[3] or owner[3] ~= ARGV[2] then return 0 end
redis.call('HSET', key, unpack(ARGV, 5))
if owner[4] == 'BUILD' then
  local fn = 'faas:function:' .. owner[5] .. '/' .. owner[6]
  local built = version_key(owner[5], owner[6], owner[7])
  -- The function may have been deleted while this was building.
  if redis.call('EXISTS', built) == 1 then
    local result = redis.call('HMGET', key, 'output', 'error')
    if ARGV[4] == 'COMPLETED' then
      redis.call('HSET', built, 'status', 'READY', 'classes', result[1])
      if tonumber(redis.call('HGET', fn, 'active') or '0') < tonumber(owner[7]) then
        redis.call('HSET', fn, 'active', owner[7])
      end
    else
      redis.call('HSET', built, 'status', 'FAILED', 'error', result[2] or ARGV[4])
    end
  end
  redis.call('HDEL', key, 'output')
end
ended(key, ARGV[1], ARGV[4], clock())
return 1
