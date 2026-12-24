-- Deletes every version of a function. The version counter stays, so a number is never used
-- again for different code.   ARGV: owner, function
local owner, name = ARGV[1], ARGV[2]
if redis.call('ZREM', 'faas:functions:' .. owner, name) == 0 then return 0 end
local key = 'faas:function:' .. owner .. '/' .. name
for version = 1, tonumber(redis.call('HGET', key, 'latest')) do
  if redis.call('DEL', version_key(owner, name, version)) == 1 then redis.call('HINCRBY', 'faas:versions', owner, -1) end
end
redis.call('HDEL', key, 'active')
return 1
