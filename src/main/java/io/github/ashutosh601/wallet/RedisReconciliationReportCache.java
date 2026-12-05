package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name="wallet.cache.redis-enabled",havingValue="true")
public class RedisReconciliationReportCache implements ReconciliationReportCache {
    private static final Logger log=LoggerFactory.getLogger(RedisReconciliationReportCache.class);
    private final StringRedisTemplate redis;private final ObjectMapper json;
    public RedisReconciliationReportCache(StringRedisTemplate redis,ObjectMapper json){this.redis=redis;this.json=json;}
    public Optional<ReconciliationService.Report> get(UUID id){
        try{String value=redis.opsForValue().get(key(id));return value==null?Optional.empty():Optional.of(json.readValue(value,ReconciliationService.Report.class));}
        catch(Exception failure){log.warn("Reconciliation cache read failed; using PostgreSQL",failure);return Optional.empty();}
    }
    public void put(ReconciliationService.Report report){
        try{redis.opsForValue().set(key(report.id()),json.writeValueAsString(report),Duration.ofMinutes(5));}
        catch(Exception failure){log.warn("Reconciliation cache write failed",failure);}
    }
    private String key(UUID id){return "wallet:reconciliation-report:"+id;}
}
