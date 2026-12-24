-- Deletes finished jobs, oldest first, while they are too old or take up too much of Redis.
-- Returns how many it deleted; it stops at 200 so that it never holds Redis up for long.
-- ARGV: ms to keep a finished job, percent of Redis that finished jobs may use
local oldest = clock() - tonumber(ARGV[1])
local _, max = storage()
local allowed = max > 0 and max * tonumber(ARGV[2]) / 100 or math.huge
local bytes = tonumber(redis.call('GET', 'faas:finished-bytes') or '0')
for deleted = 0, 199 do
  local first = redis.call('ZRANGE', 'faas:finished', 0, 0, 'WITHSCORES')
  local id = first[1]
  if not id or (tonumber(first[2]) > oldest and bytes <= allowed) then return deleted end
  local key = 'faas:job:' .. id
  local job = redis.call('HMGET', key, 'size', 'idem')
  bytes = redis.call('DECRBY', 'faas:finished-bytes', job[1] or 0)
  if job[2] then redis.call('DEL', 'faas:idem:' .. job[2]) end
  redis.call('DEL', key)
  for _, index in ipairs({'faas:finished', 'faas:jobs', 'faas:abandoned'}) do redis.call('ZREM', index, id) end
end
return 200
