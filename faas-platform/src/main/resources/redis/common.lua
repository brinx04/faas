-- Shared by the other scripts: Scripts.java puts this in front of each of them.
--
-- An owner is the name an API key belongs to. Only `per_queue` jobs of one owner are in the shared
-- queue at a time, running ones included. The rest wait in that owner's own list, so one owner
-- cannot fill the queue ahead of everybody else.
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

-- Why an owner may not add a job now, or nil if it may.
local function refusal(owner, capacity, per_owner, percent)
  if tonumber(redis.call('HGET', 'faas:active', owner) or '0') >= tonumber(per_owner) then return 'OWNER_FULL' end
  if tonumber(redis.call('GET', 'faas:active-total') or '0') >= tonumber(capacity) then return 'FULL' end
  if storage_full(percent) then return 'STORAGE_FULL' end
end

local function to_queue(id)
  redis.call('HSET', 'faas:job:' .. id, 'entry', redis.call('XADD', 'faas:queue', '*', 'job', id))
  redis.call('PUBLISH', 'faas:wake', id)
end

-- Queues a new job whose fields are already stored.
local function add(owner, id, now, per_queue)
  redis.call('ZADD', 'faas:jobs:' .. owner, now, id)
  redis.call('INCR', 'faas:active-total')
  local active = redis.call('HINCRBY', 'faas:active', owner, 1)
  if active - redis.call('LLEN', 'faas:waiting:' .. owner) <= tonumber(per_queue) then
    to_queue(id)
  else
    redis.call('HSET', 'faas:job:' .. id, 'entry', '')
    redis.call('RPUSH', 'faas:waiting:' .. owner, id)
  end
end

local function version_key(owner, name, version)
  return 'faas:function:' .. owner .. '/' .. name .. ':' .. version
end

-- If the job was building a function version, that version will never be ready.
local function fail_build(key, why)
  local job = redis.call('HMGET', key, 'kind', 'owner', 'function', 'version')
  if job[1] == 'BUILD' then
    local built = version_key(job[2], job[3], job[4])
    if redis.call('EXISTS', built) == 1 then redis.call('HSET', built, 'status', 'FAILED', 'error', why) end
  end
end

-- Everything that must happen when a job ends, however it ended. From here on trim.lua may delete it.
local function ended(key, id, status, now)
  local job = redis.call('HMGET', key, 'owner', 'entry')
  local owner, entry = job[1], job[2]
  if entry == '' then
    redis.call('LREM', 'faas:waiting:' .. owner, 1, id)
  else
    redis.call('XACK', 'faas:queue', 'workers', entry)
    redis.call('XDEL', 'faas:queue', entry)
    local next_id = redis.call('LPOP', 'faas:waiting:' .. owner)
    if next_id then to_queue(next_id) end
  end
  redis.call('HINCRBY', 'faas:active', owner, -1)
  redis.call('DECR', 'faas:active-total')
  redis.call('HINCRBY', 'faas:totals:' .. owner, status, 1)
  local size = redis.call('MEMORY', 'USAGE', key, 'SAMPLES', 0)
  redis.call('HSET', key, 'status', status, 'finishedAt', now, 'size', size)
  redis.call('ZADD', 'faas:finished:' .. owner, now, id)
  redis.call('HINCRBY', 'faas:finished-bytes', owner, size)
end

