-- Adds a version of a function and queues its build. Sending the latest code again changes nothing.
-- ARGV: function, code, code hash, job id, capacity, most versions kept in all, build timeout seconds,
--       percent of Redis at which new versions are refused
local name, code, hash, id, capacity, max, timeout, percent = unpack(ARGV)
local key = 'faas:function:' .. name
local latest = redis.call('HGET', key, 'latest')
if latest then
  local old = redis.call('HMGET', key .. ':' .. latest, 'hash', 'status')
  if old[1] == hash and old[2] ~= 'FAILED' then return {'EXISTING', latest} end
end
if redis.call('XLEN', 'faas:queue') >= tonumber(capacity) then return {'FULL'} end
if storage_full(percent) then return {'STORAGE_FULL'} end
if tonumber(redis.call('GET', 'faas:versions') or '0') >= tonumber(max) then return {'LIMIT'} end
local now = clock()
local version = tostring(redis.call('HINCRBY', key, 'latest', 1))
redis.call('INCR', 'faas:versions')
redis.call('HSET', key .. ':' .. version, 'code', code, 'hash', hash, 'status', 'BUILDING', 'createdAt', now)
redis.call('ZADD', 'faas:functions', now, name)
local entry = redis.call('XADD', 'faas:queue', '*', 'job', id)
redis.call('HSET', 'faas:job:' .. id, 'id', id, 'kind', 'BUILD', 'content', code, 'timeoutSeconds', timeout,
  'function', name, 'version', version, 'status', 'QUEUED', 'attempts', 0, 'submittedAt', now, 'entry', entry)
redis.call('ZADD', 'faas:jobs', now, id)
redis.call('PUBLISH', 'faas:wake', id)
return {'ACCEPTED', version}
