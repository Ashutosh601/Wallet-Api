package io.github.ashutosh601.wallet;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name="wallet.outbox.kafka-enabled",havingValue="true")
public class KafkaWalletEventListener {
    private final IdempotentEventReceiptService receipts;
    public KafkaWalletEventListener(IdempotentEventReceiptService receipts){this.receipts=receipts;}
    @KafkaListener(topics="${wallet.outbox.topic:wallet-events}",groupId="${WALLET_KAFKA_CONSUMER_GROUP:wallet-api}")
    @Transactional public void receive(@Header(KafkaHeaders.RECEIVED_KEY) String key,String payload){receipts.consume(UUID.fromString(key),payload);}
}
