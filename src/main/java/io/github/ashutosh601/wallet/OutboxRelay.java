package io.github.ashutosh601.wallet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.UUID;
import java.time.Clock;
import java.time.Duration;

@Component
public class OutboxRelay {
    private static final Logger log=LoggerFactory.getLogger(OutboxRelay.class);
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final OutboxPublisher publisher;private final UUID workerId=UUID.randomUUID();
    private final FailureCircuitBreaker breaker=new FailureCircuitBreaker(5,Duration.ofSeconds(30),Clock.systemUTC());
    public OutboxRelay(JdbcTemplate jdbc,TransactionTemplate tx,OutboxPublisher publisher){this.jdbc=jdbc;this.tx=tx;this.publisher=publisher;}
    @Scheduled(initialDelayString="${wallet.outbox.initial-delay-ms:5000}",fixedDelayString="${wallet.outbox.poll-delay-ms:5000}")
    public void scheduledRun(){processBatch();}
    public int processBatch(){
        if(breaker.isOpen())return 0;
        List<OutboxEvent> claimed=tx.execute(status->{
            List<OutboxEvent> rows=jdbc.query("SELECT event_id,aggregate_id,event_type,payload FROM outbox_events WHERE published_at IS NULL AND next_attempt_at<=CURRENT_TIMESTAMP AND (locked_until IS NULL OR locked_until<CURRENT_TIMESTAMP) ORDER BY created_at,event_id LIMIT 50 FOR UPDATE SKIP LOCKED",
                    (rs,n)->new OutboxEvent(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getString(4)));
            for(OutboxEvent e:rows)jdbc.update("UPDATE outbox_events SET lock_owner=?,locked_until=CURRENT_TIMESTAMP+INTERVAL '30 seconds',attempt_count=attempt_count+1 WHERE event_id=?",workerId,e.eventId);
            return rows;
        });
        if(claimed==null||claimed.isEmpty())return 0;
        int published=0;
        for(OutboxEvent event:claimed){
            if(breaker.isOpen()){
                jdbc.update("UPDATE outbox_events SET lock_owner=NULL,locked_until=NULL WHERE event_id=? AND lock_owner=?",event.eventId,workerId);
                continue;
            }
            try{
                publisher.publish(event.eventId,event.aggregateId,event.eventType,event.payload);
                breaker.recordSuccess();
                jdbc.update("UPDATE outbox_events SET published_at=CURRENT_TIMESTAMP,lock_owner=NULL,locked_until=NULL,last_error=NULL WHERE event_id=? AND lock_owner=?",event.eventId,workerId);
                published++;
            }catch(Exception failure){
                breaker.recordFailure();
                String message=failure.getMessage()==null?failure.getClass().getSimpleName():failure.getMessage();
                jdbc.update("UPDATE outbox_events SET lock_owner=NULL,locked_until=NULL,last_error=?,next_attempt_at=CURRENT_TIMESTAMP+(LEAST(power(2,LEAST(attempt_count,12))::int,3600)*INTERVAL '1 second') WHERE event_id=? AND lock_owner=?",message.substring(0,Math.min(message.length(),1000)),event.eventId,workerId);
                log.warn("Outbox event {} will be retried",event.eventId,failure);
            }
        }
        return published;
    }
    private record OutboxEvent(UUID eventId,UUID aggregateId,String eventType,String payload) { }
}
