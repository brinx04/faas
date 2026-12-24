-- Gives a job back unfinished because its worker is shutting down. This attempt is not counted.
-- ARGV: job id, entry, attempt
local key = 'faas:job:' .. ARGV[1]
local owner = redis.call('HMGET', key, 'status', 'attempts', 'entry')
-- A job that was given back gets a new entry but the same attempt number, so check both.
if owner[1] ~= 'RUNNING' or owner[2] ~= ARGV[3] or owner[3] ~= ARGV[2] then return 0 end
redis.call('XACK', 'faas:queue', 'workers', ARGV[2])
redis.call('XDEL', 'faas:queue', ARGV[2])
local entry = redis.call('XADD', 'faas:queue', '*', 'job', ARGV[1])
redis.call('HSET', key, 'status', 'QUEUED', 'entry', entry)
redis.call('HINCRBY', key, 'attempts', -1)
redis.call('PUBLISH', 'faas:wake', ARGV[1])
return 1
