-- Returns bytes in use, the most Redis may use, bytes of finished jobs, and 1 if new jobs are refused.
-- ARGV: percent of Redis at which new jobs are refused
local used, max = storage()
local finished = 0
for _, bytes in ipairs(redis.call('HVALS', 'faas:finished-bytes')) do finished = finished + tonumber(bytes) end
return {used, max, finished, storage_full(ARGV[1]) and 1 or 0}
