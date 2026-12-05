package io.github.ashutosh601.wallet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name="wallet.outbox.kafka-enabled",havingValue="true")
public class KafkaOutboxPublisher implements OutboxPublisher {
    private final KafkaTemplate<String,String> kafka;private final String topic;
    public KafkaOutboxPublisher(KafkaTemplate<String,String> kafka,@Value("${wallet.outbox.topic:wallet-events}")String topic){this.kafka=kafka;this.topic=topic;}
    @Override public void publish(UUID eventId,UUID aggregateId,String eventType,String payload)throws Exception{
        CompletableFuture<?> accepted=kafka.send(topic,eventId.toString(),payload);
        accepted.orTimeout(10,TimeUnit.SECONDS).join();
    }
}
