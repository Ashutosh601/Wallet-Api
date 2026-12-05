package io.github.ashutosh601.wallet;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Small process-local breaker around an unreliable outbox transport; database retries remain durable. */
public class FailureCircuitBreaker {
    private final int threshold;private final Duration openFor;private final Clock clock;
    private int failures;private Instant openUntil=Instant.MIN;
    public FailureCircuitBreaker(int threshold,Duration openFor,Clock clock){this.threshold=threshold;this.openFor=openFor;this.clock=clock;}
    public synchronized boolean isOpen(){return clock.instant().isBefore(openUntil);}
    public synchronized void recordSuccess(){failures=0;openUntil=Instant.MIN;}
    public synchronized void recordFailure(){if(++failures>=threshold){openUntil=clock.instant().plus(openFor);failures=0;}}
}
