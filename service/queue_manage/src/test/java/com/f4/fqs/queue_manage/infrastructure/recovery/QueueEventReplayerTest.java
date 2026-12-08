package com.f4.fqs.queue_manage.infrastructure.recovery;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.util.CommonConstraints;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 임베디드 Kafka 에 큐 이벤트를 넣고, 처음부터 끝까지 한 번 읽고 멈추는지 확인해요. */
class QueueEventReplayerTest {

    private static EmbeddedKafkaBroker broker;

    @BeforeAll
    static void start() {
        broker = new EmbeddedKafkaKraftBroker(1, 3, CommonConstraints.QUEUE_EVENTS_TOPIC);
        broker.afterPropertiesSet();
    }

    @AfterAll
    static void stop() {
        if (broker != null) broker.destroy();
    }

    @Test
    void 처음부터_시작_시점의_끝까지_읽고_큐_안의_순서를_지킨다() throws Exception {
        List<UUID> users = new ArrayList<>();
        try (KafkaProducer<String, QueueEvent> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class))) {
            for (int i = 1; i <= 50; i++) {
                UUID u = UUID.randomUUID();
                users.add(u);
                QueueEvent e = QueueEvent.addQueue(7L, 42L, u, i);
                producer.send(new ProducerRecord<>(CommonConstraints.QUEUE_EVENTS_TOPIC, e.partitionKey(), e));
                QueueEvent other = QueueEvent.addQueue(8L, 43L, UUID.randomUUID(), i);
                producer.send(new ProducerRecord<>(CommonConstraints.QUEUE_EVENTS_TOPIC, other.partitionKey(), other));
            }
            producer.flush();
        }

        List<QueueEvent> read = new ArrayList<>();
        new QueueEventReplayer(broker.getBrokersAsString(), Duration.ofSeconds(30)).replay(read::add);

        assertThat(read).hasSize(100);
        assertThat(read.stream().filter(e -> e.queueId() == 42L).map(QueueEvent::userId).toList())
                .containsExactlyElementsOf(users);
        assertThat(read.stream().filter(e -> e.queueId() == 42L).map(QueueEvent::seq).toList())
                .isSorted();
    }
}
