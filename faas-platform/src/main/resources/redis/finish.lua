-- Records a result, only for the attempt that owns the job. A late worker gets 0 and changes nothing.
-- ARGV: job id, entry, attempt, seconds to keep, status, then field, value, field, value...
local key = 'faas:job:' .. ARGV[1]
local owner = redis.call('HMGET', key, 'status', 'attempts', 'entry')
-- A job that was given back gets a new entry but the same attempt number, so check both.
if owner[1] ~= 'RUNNING' or owner[2] ~= ARGV[3] or owner[3] ~= ARGV[2] then return 0 end
local t = redis.call('TIME')
redis.call('HSET', key, 'status', ARGV[5], 'finishedAt', t[1] * 1000 + math.floor(t[2] / 1000), unpack(ARGV, 6))
redis.call('EXPIRE', key, ARGV[4])
redis.call('XACK', 'faas:queue', 'workers', ARGV[2])
redis.call('XDEL', 'faas:queue', ARGV[2])
redis.call('HINCRBY', 'faas:totals', ARGV[5], 1)
return 1
