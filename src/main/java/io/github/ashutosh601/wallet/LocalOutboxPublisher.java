package io.github.ashutosh601.wallet;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local sink for development and tests; production can enable the Kafka publisher. */
@Component
@ConditionalOnProperty(name="wallet.outbox.kafka-enabled",havingValue="false",matchIfMissing=true)
public class LocalOutboxPublisher implements OutboxPublisher {
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final AtomicBoolean failNext=new AtomicBoolean();
    public LocalOutboxPublisher(JdbcTemplate jdbc){this.jdbc=jdbc;}
    @Override public void publish(UUID eventId,UUID aggregateId,String eventType,String payload){
        if(failNext.compareAndSet(true,false))throw new IllegalStateException("Simulated outbox publisher failure");
        jdbc.update("INSERT INTO local_event_deliveries(event_id,event_type,payload) VALUES (?,?,?) ON CONFLICT(event_id) DO NOTHING",eventId,eventType,payload);
    }
    public void failNextPublish(){failNext.set(true);}
}
