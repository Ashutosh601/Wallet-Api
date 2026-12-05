package io.github.ashutosh601.wallet;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import static org.junit.jupiter.api.Assertions.*;

class FailureCircuitBreakerTest {
    @Test void opensAfterThresholdAndClosesAfterTimeoutOrSuccessfulHalfOpenCall(){
        MutableClock clock=new MutableClock();FailureCircuitBreaker breaker=new FailureCircuitBreaker(2,Duration.ofSeconds(30),clock);
        breaker.recordFailure();assertFalse(breaker.isOpen());breaker.recordFailure();assertTrue(breaker.isOpen());
        clock.advance(Duration.ofSeconds(31));assertFalse(breaker.isOpen());breaker.recordFailure();breaker.recordSuccess();breaker.recordFailure();
        assertFalse(breaker.isOpen());
    }
    private static final class MutableClock extends Clock{
        private Instant now=Instant.parse("2026-01-01T00:00:00Z");
        public ZoneId getZone(){return ZoneId.of("UTC");}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return now;}
        void advance(Duration duration){now=now.plus(duration);}
    }
}
