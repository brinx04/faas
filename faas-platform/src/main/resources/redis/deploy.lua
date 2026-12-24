-- Adds a version of a function and queues its build. Sending the latest code again changes nothing.
-- ARGV: owner, function, code, code hash, job id, most versions per owner, build timeout seconds,
--       then the same limits as submit.lua
local owner, name, code, hash, id, max, timeout = unpack(ARGV, 1, 7)
local key = 'faas:function:' .. owner .. '/' .. name
local latest = redis.call('HGET', key, 'latest')
if latest then
  local old = redis.call('HMGET', version_key(owner, name, latest), 'hash', 'status')
  if old[1] == hash and old[2] ~= 'FAILED' then return {'EXISTING', latest} end
end
if tonumber(redis.call('HGET', 'faas:versions', owner) or '0') >= tonumber(max) then return {'LIMIT'} end
local why = refusal(owner, ARGV[8], ARGV[9], ARGV[10])
if why then return {why} end
local now = clock()
local version = tostring(redis.call('HINCRBY', key, 'latest', 1))
redis.call('HINCRBY', 'faas:versions', owner, 1)
redis.call('HSET', version_key(owner, name, version), 'code', code, 'hash', hash, 'status', 'BUILDING', 'createdAt', now)
redis.call('ZADD', 'faas:functions:' .. owner, now, name)
redis.call('HSET', 'faas:job:' .. id, 'id', id, 'owner', owner, 'kind', 'BUILD', 'content', code, 'timeoutSeconds', timeout,
  'function', name, 'version', version, 'status', 'QUEUED', 'attempts', 0, 'submittedAt', now)
add(owner, id, now, ARGV[11])
return {'ACCEPTED', version}
