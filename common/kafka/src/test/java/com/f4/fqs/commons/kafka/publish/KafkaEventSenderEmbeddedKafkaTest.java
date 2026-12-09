package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.message.QueueEvent;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 자동 구성과 같은 프로듀서 설정으로 실제(임베디드) 브로커에 보내서, 소비자가 받는 모양까지 확인해요.
 */
class KafkaEventSenderEmbeddedKafkaTest {

    private static EmbeddedKafkaBroker broker;
    private static KafkaEventSender sender;

    @BeforeAll
    static void startBroker() {
        broker = new EmbeddedKafkaKraftBroker(1, 1, "fqs.queue-events", "queue-a");
        broker.afterPropertiesSet();
        KafkaProperties properties = new KafkaProperties();
        properties.setBootstrapServers(java.util.List.of(broker.getBrokersAsString()));
        sender = new KafkaEventSender(com.f4.fqs.commons.kafka.config.FqsKafkaAutoConfiguration
                .producerConfig(properties.buildProducerProperties(null), Duration.ofSeconds(10)));
    }

    @AfterAll
    static void stopBroker() {
        if (sender != null) sender.destroy();
        if (broker != null) broker.destroy();
    }

    @Test
    void 보낸_이벤트가_브로커에_큐_키로_도착하고_타입_헤더_없이_읽힌다() {
        QueueEventPublisher publisher = new QueueEventPublisher(sender, new EventPublishMetrics(null));
        UUID userId = UUID.randomUUID();
        QueueEvent add = QueueEvent.addQueue(7L, 42L, userId, 3L);

        assertThat(publisher.publish(add)).succeedsWithin(Duration.ofSeconds(15));
        assertThat(publisher.publishTo("queue-a", add)).succeedsWithin(Duration.ofSeconds(15));

        for (String topic : new String[]{"fqs.queue-events", "queue-a"}) {
            try (Consumer<String, QueueEvent> consumer = consumer(topic)) {
                ConsumerRecord<String, QueueEvent> record =
                        KafkaTestUtils.getSingleRecord(consumer, topic, Duration.ofSeconds(15));
                assertThat(record.key()).isEqualTo("7:42");
                // 클래스 이름 헤더가 없어야 패키지를 옮겨도 소비자가 안 깨져요.
                assertThat(record.headers().lastHeader("__TypeId__")).isNull();
                assertThat(record.value().userId()).isEqualTo(userId);
                assertThat(record.value().seq()).isEqualTo(3L);
                assertThat(record.value().eventId()).isEqualTo(add.eventId());
                assertThat(record.value().occurredAt()).isEqualTo(add.occurredAt());
            }
        }
    }

    private static Consumer<String, QueueEvent> consumer(String topic) {
        Map<String, Object> props = KafkaTestUtils.consumerProps("test-" + topic, "false", broker);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        JsonDeserializer<QueueEvent> valueDeserializer = new JsonDeserializer<>(QueueEvent.class, false);
        Consumer<String, QueueEvent> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), valueDeserializer).createConsumer();
        broker.consumeFromAnEmbeddedTopic(consumer, topic);
        return consumer;
    }
}
