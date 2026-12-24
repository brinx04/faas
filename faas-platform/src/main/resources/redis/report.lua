-- Says that a worker is alive.   ARGV: worker id, slots, jobs running
redis.call('HSET', 'faas:worker:' .. ARGV[1], 'slots', ARGV[2], 'running', ARGV[3])
redis.call('EXPIRE', 'faas:worker:' .. ARGV[1], 3600)
redis.call('ZADD', 'faas:workers', clock(), ARGV[1])
return 1
