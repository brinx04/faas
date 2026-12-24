-- Shared by the other scripts: Scripts.java puts this in front of each of them.
local function clock()
  local t = redis.call('TIME')
  return t[1] * 1000 + math.floor(t[2] / 1000)
end

-- Bytes in use, and the most Redis may use (0 for no limit).
local function storage()
  local info = redis.call('INFO', 'memory')
  return tonumber(info:match('used_memory:(%d+)')), tonumber(info:match('\nmaxmemory:(%d+)'))
end

-- New work stops before Redis is full. The rest is kept for the results of work already accepted.
local function storage_full(percent)
  local used, max = storage()
  return max > 0 and used * 100 >= max * tonumber(percent)
end

-- If the job was building a function version, that version will never be ready.
local function fail_build(key, why)
  local job = redis.call('HMGET', key, 'kind', 'function', 'version')
  if job[1] == 'BUILD' then
    local built = 'faas:function:' .. job[2] .. ':' .. job[3]
    if redis.call('EXISTS', built) == 1 then redis.call('HSET', built, 'status', 'FAILED', 'error', why) end
  end
end

-- Everything that must happen when a job ends, however it ended. From here on trim.lua may delete it.
local function ended(key, id, entry, status, now)
  redis.call('XACK', 'faas:queue', 'workers', entry)
  redis.call('XDEL', 'faas:queue', entry)
  redis.call('HINCRBY', 'faas:totals', status, 1)
  local size = redis.call('MEMORY', 'USAGE', key, 'SAMPLES', 0)
  redis.call('HSET', key, 'status', status, 'finishedAt', now, 'size', size)
  redis.call('ZADD', 'faas:finished', now, id)
  redis.call('INCRBY', 'faas:finished-bytes', size)
end

