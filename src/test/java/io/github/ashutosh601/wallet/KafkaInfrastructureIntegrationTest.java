package io.github.ashutosh601.wallet;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker=true)
class KafkaInfrastructureIntegrationTest {
    @Container static final KafkaContainer KAFKA=new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));

    @Test void outboxPublisherDeliversKeyedEventToKafka() throws Exception {
        String topic="wallet-test-"+UUID.randomUUID();
        try(AdminClient admin=AdminClient.create(Map.of("bootstrap.servers",KAFKA.getBootstrapServers()))){
            admin.createTopics(List.of(new NewTopic(topic,1,(short)1))).all().get();
        }
        Map<String,Object> producerProperties=Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,StringSerializer.class,ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,StringSerializer.class,
                ProducerConfig.ACKS_CONFIG,"all");
        DefaultKafkaProducerFactory<String,String> producerFactory=new DefaultKafkaProducerFactory<>(producerProperties);
        try{
            KafkaTemplate<String,String> template=new KafkaTemplate<>(producerFactory);
            UUID event=UUID.randomUUID();String payload="{\"type\":\"WALLET_OPENED\"}";
            new KafkaOutboxPublisher(template,topic).publish(event,UUID.randomUUID(),"WALLET_OPENED",payload);
            Properties consumerProperties=new Properties();consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,KAFKA.getBootstrapServers());
            consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG,"test-"+UUID.randomUUID());consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,"earliest");
            consumerProperties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,StringDeserializer.class);
            consumerProperties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,StringDeserializer.class);
            consumerProperties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,"false");
            try(KafkaConsumer<String,String> consumer=new KafkaConsumer<>(consumerProperties)){
                consumer.subscribe(List.of(topic));var deadline=System.nanoTime()+Duration.ofSeconds(15).toNanos();
                while(System.nanoTime()<deadline){
                    var records=consumer.poll(Duration.ofMillis(250));
                    if(!records.isEmpty()){
                        var record=records.iterator().next();assertEquals(event.toString(),record.key());assertEquals(payload,record.value());return;
                    }
                }
                fail("Kafka did not deliver the outbox message before timeout");
            }
        }finally{producerFactory.destroy();}
    }
}
