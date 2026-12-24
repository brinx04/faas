-- Deletes finished jobs, oldest first: those that are too old, then those of any owner that uses more
-- than its share, then those of whoever uses most until all of them together fit.
-- Returns how many it deleted; it stops at 200 so that it never holds Redis up for long.
-- ARGV: ms to keep a finished job, percent of Redis for all finished jobs, percent for one owner's
local oldest = clock() - tonumber(ARGV[1])
local _, max = storage()
local allowed, allowed_each = math.huge, math.huge
if max > 0 then allowed, allowed_each = max * tonumber(ARGV[2]) / 100, max * tonumber(ARGV[3]) / 100 end
local deleted, total, bytes = 0, 0, {}
local all = redis.call('HGETALL', 'faas:finished-bytes')
for i = 1, #all, 2 do
  bytes[all[i]] = tonumber(all[i + 1])
  total = total + bytes[all[i]]
end

local function delete(owner, id)
  local key = 'faas:job:' .. id
  local job = redis.call('HMGET', key, 'size', 'idem')
  local size = tonumber(job[1] or '0')
  bytes[owner], total, deleted = bytes[owner] - size, total - size, deleted + 1
  redis.call('HINCRBY', 'faas:finished-bytes', owner, -size)
  if job[2] then redis.call('DEL', 'faas:idem:' .. owner .. ':' .. job[2]) end
  redis.call('DEL', key)
  for _, index in ipairs({'faas:finished:', 'faas:jobs:', 'faas:abandoned:'}) do redis.call('ZREM', index .. owner, id) end
end

for owner in pairs(bytes) do
  while deleted < 200 do
    local first = redis.call('ZRANGE', 'faas:finished:' .. owner, 0, 0, 'WITHSCORES')
    if not first[1] or (tonumber(first[2]) > oldest and bytes[owner] <= allowed_each) then break end
    delete(owner, first[1])
  end
end
while total > allowed and deleted < 200 do
  local most
  for owner in pairs(bytes) do
    if not most or bytes[owner] > bytes[most] then most = owner end
  end
  local first = redis.call('ZRANGE', 'faas:finished:' .. most, 0, 0)
  if not first[1] then break end
  delete(most, first[1])
end
return deleted
