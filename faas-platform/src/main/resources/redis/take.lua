-- Hands one job to a worker: first a job whose worker has gone quiet, otherwise the next new one.
-- Taking the entry and recording the attempt are one step, so a crash cannot fall between them.
-- ARGV: worker id, lease ms, max attempts, seconds to keep a finished job
local worker, lease, max, keep = ARGV[1], ARGV[2], tonumber(ARGV[3]), ARGV[4]
local t = redis.call('TIME')
local now = t[1] * 1000 + math.floor(t[2] / 1000)

local function next_entry()
  -- One call looks at only COUNT * 10 entries, so follow the cursor to the end.
  local cursor = '0-0'
  repeat
    local reply = redis.call('XAUTOCLAIM', 'faas:queue', 'workers', worker, lease, cursor, 'COUNT', 1)
    if reply[2][1] then return reply[2][1] end
    cursor = reply[1]
  until cursor == '0-0'
  local new = redis.call('XREADGROUP', 'GROUP', 'workers', worker, 'COUNT', 1, 'STREAMS', 'faas:queue', '>')
  return new and new[1][2][1]
end

-- If the job was building a function version, that version will never be ready.
local function fail_build(key, why)
  local job = redis.call('HMGET', key, 'kind', 'function', 'version')
  if job[1] == 'BUILD' then
    local built = 'faas:function:' .. job[2] .. ':' .. job[3]
    if redis.call('EXISTS', built) == 1 then redis.call('HSET', built, 'status', 'FAILED', 'error', why) end
  end
end

while true do
  local entry = next_entry()
  if not entry then return nil end
  local id = entry[2][2]
  local key = 'faas:job:' .. id
  local status = redis.call('HGET', key, 'status')
  if status == 'QUEUED' or status == 'RUNNING' then
    if tonumber(redis.call('HGET', key, 'attempts')) < max then
      local attempt = redis.call('HINCRBY', key, 'attempts', 1)
      redis.call('HSET', key, 'status', 'RUNNING', 'workerId', worker, 'startedAt', now)
      local job = redis.call('HMGET', key, 'content', 'timeoutSeconds', 'kind', 'function', 'version')
      return {id, entry[1], tostring(attempt), job[1], job[2], job[3], job[4] or '', job[5] or ''}
    end
    redis.call('HSET', key, 'status', 'ABANDONED', 'finishedAt', now, 'error',
      'Given up after ' .. max .. ' attempts, because the worker stopped or could not run it each time')
    fail_build(key, 'The build was given up')
    redis.call('EXPIRE', key, keep)
    redis.call('ZADD', 'faas:abandoned', now, id)
    redis.call('HINCRBY', 'faas:totals', 'ABANDONED', 1)
  end
  redis.call('XACK', 'faas:queue', 'workers', entry[1])
  redis.call('XDEL', 'faas:queue', entry[1])
end
