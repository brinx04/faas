-- Cancels a job that has not finished. A running attempt loses its ownership, and its worker
-- notices at the next renewal and stops the container.   ARGV: job id, owner
local key = 'faas:job:' .. ARGV[1]
local job = redis.call('HMGET', key, 'status', 'owner')
if not job[1] or job[2] ~= ARGV[2] then return 'UNKNOWN' end
if job[1] ~= 'QUEUED' and job[1] ~= 'RUNNING' then return job[1] end
fail_build(key, 'The build was cancelled')
ended(key, ARGV[1], 'CANCELLED', clock())
return 'CANCELLED'
