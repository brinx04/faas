-- Accepts a job, or says why not. Nothing is written unless it is accepted.
-- ARGV: id, owner, timeout seconds, idempotency key ('' for none), request hash, kind (RUN or CALL),
--       code or input, function, version ('' for the latest that is ready),
--       then the limits: jobs in all, jobs per owner, percent of Redis, jobs per owner in the queue
local id, owner, timeout, idem, hash, kind, content, name, version = unpack(ARGV, 1, 9)
local idem_key = 'faas:idem:' .. owner .. ':' .. idem
if idem ~= '' then
  local seen = redis.call('HMGET', idem_key, 'job', 'hash')
  if seen[1] then
    if seen[2] ~= hash then return {'MISMATCH'} end
    return {'EXISTING', seen[1]}
  end
end
if kind == 'CALL' then
  if version == '' then version = redis.call('HGET', 'faas:function:' .. owner .. '/' .. name, 'active') or '' end
  if redis.call('HGET', version_key(owner, name, version), 'status') ~= 'READY' then return {'NOT_READY'} end
end
local why = refusal(owner, ARGV[10], ARGV[11], ARGV[12])
if why then return {why} end
local now = clock()
local key = 'faas:job:' .. id
redis.call('HSET', key, 'id', id, 'owner', owner, 'kind', kind, 'content', content, 'timeoutSeconds', timeout,
  'status', 'QUEUED', 'attempts', 0, 'submittedAt', now)
if kind == 'CALL' then redis.call('HSET', key, 'function', name, 'version', version) end
if idem ~= '' then
  redis.call('HSET', idem_key, 'job', id, 'hash', hash)
  redis.call('HSET', key, 'idem', idem) -- so that the idempotency key is deleted with its job
end
add(owner, id, now, ARGV[13])
return {'ACCEPTED', id}
