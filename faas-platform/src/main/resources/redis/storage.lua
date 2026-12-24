-- Returns bytes in use, the most Redis may use, bytes of finished jobs, and 1 if new jobs are refused.
-- ARGV: percent of Redis at which new jobs are refused
local used, max = storage()
return {used, max, tonumber(redis.call('GET', 'faas:finished-bytes') or '0'), storage_full(ARGV[1]) and 1 or 0}
