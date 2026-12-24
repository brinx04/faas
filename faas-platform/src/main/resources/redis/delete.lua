-- Deletes every version of a function. The version counter stays, so a number is never used
-- again for different code.   ARGV: function
local key = 'faas:function:' .. ARGV[1]
if redis.call('ZREM', 'faas:functions', ARGV[1]) == 0 then return 0 end
for version = 1, tonumber(redis.call('HGET', key, 'latest')) do
  if redis.call('DEL', key .. ':' .. version) == 1 then redis.call('DECR', 'faas:versions') end
end
redis.call('HDEL', key, 'active')
return 1
