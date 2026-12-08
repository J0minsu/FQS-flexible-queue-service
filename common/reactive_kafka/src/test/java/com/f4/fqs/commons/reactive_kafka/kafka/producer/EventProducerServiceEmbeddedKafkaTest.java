package com.f4.fqs.commons.reactive_kafka.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.metric.EventPublishMetrics;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.reactive.ReactiveKafkaProducerTemplate;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import reactor.kafka.sender.SenderOptions;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제(임베디드) Kafka 브로커에 이벤트가 도착하는지 끝까지 확인하는 테스트.
 */
class EventProducerServiceEmbeddedKafkaTest {

    private static EmbeddedKafkaBroker broker;
    private static ReactiveKafkaProducerTemplate<String, QueueEvent> template;

    @BeforeAll
    static void startBroker() {
        broker = new EmbeddedKafkaKraftBroker(1, 1, "fqs.queue-events", "queue-a");
        broker.afterPropertiesSet();
        template = new ReactiveKafkaProducerTemplate<>(SenderOptions.create(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class,
                ProducerConfig.ACKS_CONFIG, "all")));
    }

    @AfterAll
    static void stopBroker() {
        if (template != null) template.close();
        if (broker != null) broker.destroy();
    }

    @Test
    void createEvent와_divideEvent로_보낸_이벤트가_브로커에_도착한다() {
        EventSourcingExecutor executor =
                new EventSourcingExecutor(new EventProducerService(template), Duration.ofSeconds(10), new EventPublishMetrics(null));
        UUID userId = UUID.randomUUID();
        QueueEvent add = QueueEvent.addQueue(7L, 42L, userId, 3L);

        executor.createEvent(add).block(Duration.ofSeconds(15));
        executor.divideEvent("queue-a", add).block(Duration.ofSeconds(15));

        for (String topic : new String[]{"fqs.queue-events", "queue-a"}) {
            try (Consumer<String, QueueEvent> consumer = consumer(topic)) {
                ConsumerRecord<String, QueueEvent> record =
                        KafkaTestUtils.getSingleRecord(consumer, topic, Duration.ofSeconds(15));
                assertThat(record.key()).isEqualTo("7:42");
                assertThat(record.value().userId()).isEqualTo(userId);
                assertThat(record.value().queueId()).isEqualTo(42L);
                assertThat(record.value().seq()).isEqualTo(3L);
                assertThat(record.value().eventId()).isEqualTo(add.eventId());
                // Instant 가 JSON 을 거쳐도 같은 값으로 돌아오는지 (복구 때 시간 기준으로 쓸 수 있어요)
                assertThat(record.value().occurredAt()).isEqualTo(add.occurredAt());
            }
        }
    }

    private static Consumer<String, QueueEvent> consumer(String topic) {
        Map<String, Object> props = KafkaTestUtils.consumerProps("test-" + topic, "false", broker);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        JsonDeserializer<QueueEvent> valueDeserializer = new JsonDeserializer<>(QueueEvent.class, false);
        valueDeserializer.addTrustedPackages("com.f4.fqs.commons.kafka_common.message");
        Consumer<String, QueueEvent> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), valueDeserializer).createConsumer();
        broker.consumeFromAnEmbeddedTopic(consumer, topic);
        return consumer;
    }
}
