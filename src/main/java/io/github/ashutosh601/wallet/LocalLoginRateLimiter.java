package io.github.ashutosh601.wallet;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@ConditionalOnProperty(name="wallet.rate-limit.redis-enabled",havingValue="false",matchIfMissing=true)
public class LocalLoginRateLimiter implements LoginRateLimiter {
    private final int limit; private final long windowMillis;
    private final ConcurrentHashMap<String,Window> windows=new ConcurrentHashMap<>();
    public LocalLoginRateLimiter(@Value("${wallet.security.login-limit:10}")int limit,
                                 @Value("${wallet.security.login-window-seconds:60}")long windowSeconds){this.limit=limit;this.windowMillis=windowSeconds*1000;}
    @Override public boolean allow(String key){
        long now=System.currentTimeMillis();AtomicInteger requestCount=new AtomicInteger();windows.compute(key,(k,current)->{
            if(current==null||now-current.started>=windowMillis){requestCount.set(1);return new Window(now,new AtomicInteger(1));}
            requestCount.set(current.count.incrementAndGet());return current;
        });
        if(windows.size()>4096)windows.entrySet().removeIf(entry->now-entry.getValue().started>=windowMillis);
        return requestCount.get()<=limit;
    }
    private record Window(long started,AtomicInteger count) { }
}
