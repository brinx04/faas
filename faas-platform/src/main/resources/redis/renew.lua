-- Keeps a running job's lease alive. Returns 0 if this attempt no longer owns the job.
-- ARGV: job id, entry, attempt, worker id
local owner = redis.call('HMGET', 'faas:job:' .. ARGV[1], 'status', 'attempts')
if owner[1] ~= 'RUNNING' or owner[2] ~= ARGV[3] then return 0 end
-- JUSTID resets the idle time without counting as another delivery.
redis.call('XCLAIM', 'faas:queue', 'workers', ARGV[4], 0, ARGV[2], 'JUSTID')
return 1
