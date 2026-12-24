-- Accepts a job, or says why not. Nothing is written unless it is accepted.
-- ARGV: id, code, timeout seconds, capacity, idempotency key ('' for none), request hash, seconds to keep
local id, code, timeout, capacity, idem, hash, keep = unpack(ARGV)
if idem ~= '' then
  local seen = redis.call('HMGET', 'faas:idem:' .. idem, 'job', 'hash')
  if seen[1] then
    if seen[2] ~= hash then return {'MISMATCH'} end
    return {'EXISTING', seen[1]}
  end
end
-- Entries are deleted when their job ends, so the length counts waiting and running jobs.
if redis.call('XLEN', 'faas:queue') >= tonumber(capacity) then return {'FULL'} end
local t = redis.call('TIME')
local now = t[1] * 1000 + math.floor(t[2] / 1000)
local entry = redis.call('XADD', 'faas:queue', '*', 'job', id)
redis.call('HSET', 'faas:job:' .. id, 'id', id, 'code', code, 'timeoutSeconds', timeout,
  'status', 'QUEUED', 'attempts', 0, 'submittedAt', now, 'entry', entry)
redis.call('ZADD', 'faas:jobs', now, id)
if idem ~= '' then
  redis.call('HSET', 'faas:idem:' .. idem, 'job', id, 'hash', hash)
  redis.call('EXPIRE', 'faas:idem:' .. idem, keep)
end
redis.call('PUBLISH', 'faas:wake', id)
return {'ACCEPTED', id}
