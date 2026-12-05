package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker=true)
class RedisInfrastructureIntegrationTest {
    @Container static final GenericContainer<?> REDIS=new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    private LettuceConnectionFactory factory;

    @AfterEach void close(){if(factory!=null)factory.destroy();}

    @Test void redisRateLimitIsAtomicAndSharedAcrossInstances(){
        StringRedisTemplate template=template();
        RedisLoginRateLimiter first=new RedisLoginRateLimiter(template,2,60),second=new RedisLoginRateLimiter(template,2,60);
        String key="test-"+UUID.randomUUID();assertTrue(first.allow(key));assertTrue(second.allow(key));assertFalse(first.allow(key));
    }

    @Test void immutableReconciliationReportCanRoundTripThroughRedis(){
        RedisReconciliationReportCache cache=new RedisReconciliationReportCache(template(),new ObjectMapper().findAndRegisterModules());
        ReconciliationService.Report expected=new ReconciliationService.Report(UUID.randomUUID(),"provider",LocalDate.now(),2,1,1,
                "DISCREPANCIES",Instant.now(),200,100);
        cache.put(expected);assertEquals(expected,cache.get(expected.id()).orElseThrow());
    }

    private StringRedisTemplate template(){
        RedisStandaloneConfiguration config=new RedisStandaloneConfiguration(REDIS.getHost(),REDIS.getFirstMappedPort());
        factory=new LettuceConnectionFactory(config);factory.afterPropertiesSet();
        StringRedisTemplate template=new StringRedisTemplate(factory);template.afterPropertiesSet();return template;
    }
}
