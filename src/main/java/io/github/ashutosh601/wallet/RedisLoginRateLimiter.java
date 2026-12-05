package io.github.ashutosh601.wallet;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.util.List;

@Component
@ConditionalOnProperty(name="wallet.rate-limit.redis-enabled",havingValue="true")
public class RedisLoginRateLimiter implements LoginRateLimiter {
    private static final DefaultRedisScript<Long> SCRIPT=new DefaultRedisScript<>(
            "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]); end; return n",Long.class);
    private final StringRedisTemplate redis;private final int limit;private final long windowSeconds;
    public RedisLoginRateLimiter(StringRedisTemplate redis,@Value("${wallet.security.login-limit:10}")int limit,
                                 @Value("${wallet.security.login-window-seconds:60}")long windowSeconds){this.redis=redis;this.limit=limit;this.windowSeconds=windowSeconds;}
    @Override public boolean allow(String key){Long count=redis.execute(SCRIPT,List.of("wallet:login:"+key),Long.toString(windowSeconds));return count!=null&&count<=limit;}
}
