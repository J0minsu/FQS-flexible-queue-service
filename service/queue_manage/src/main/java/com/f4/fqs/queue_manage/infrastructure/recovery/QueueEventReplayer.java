package com.f4.fqs.queue_manage.infrastructure.recovery;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.util.CommonConstraints;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * {@code fqs.queue-events} 를 처음부터 "읽기 시작한 순간의 끝"까지 한 번 읽어요.
 * <p>
 * 컨슈머 그룹 없이 파티션을 직접 assign 해서 오프셋을 커밋하지 않아요. 여러 번 돌려도 다른 컨슈머(event_store)에 영향이 없어요.
 * 끝 오프셋은 시작할 때 고정해요. 복구 중에는 큐 meta 가 없어서 큐 서버가 요청을 거절하므로, 그 사이 새 이벤트도 생기지 않아요.
 */
@Component
public class QueueEventReplayer {

    private final String bootstrapServers;
    private final Duration maxReplayTime;

    public QueueEventReplayer(@Value("${spring.kafka.bootstrap-servers}") String bootstrapServers,
                              @Value("${fqs.recovery.max-replay-time:5m}") Duration maxReplayTime) {
        this.bootstrapServers = bootstrapServers;
        this.maxReplayTime = maxReplayTime;
    }

    /** 이벤트를 파티션 순서대로 sink 에 넘겨요. 같은 큐는 같은 파티션이라 큐 안의 순서는 지켜져요. */
    public void replay(Consumer<QueueEvent> sink) {
        try (KafkaConsumer<String, QueueEvent> consumer = new KafkaConsumer<>(consumerProps())) {
            List<PartitionInfo> infos = consumer.partitionsFor(CommonConstraints.QUEUE_EVENTS_TOPIC, Duration.ofSeconds(10));
            if (infos == null || infos.isEmpty()) {
                return; // 토픽이 아직 없으면 복구할 이벤트도 없어요.
            }
            List<TopicPartition> partitions = infos.stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = new HashMap<>(consumer.endOffsets(partitions));
            end.entrySet().removeIf(e -> consumer.position(e.getKey()) >= e.getValue());

            Instant deadline = Instant.now().plus(maxReplayTime);
            while (!end.isEmpty()) {
                if (Instant.now().isAfter(deadline)) {
                    throw new IllegalStateException("Replay did not finish within " + maxReplayTime);
                }
                for (ConsumerRecord<String, QueueEvent> record : consumer.poll(Duration.ofMillis(500))) {
                    TopicPartition tp = new TopicPartition(record.topic(), record.partition());
                    Long stop = end.get(tp);
                    if (stop != null && record.offset() < stop) {
                        sink.accept(record.value()); // 역직렬화 실패한 레코드는 null 로 와요.
                    }
                }
                end.entrySet().removeIf(e -> consumer.position(e.getKey()) >= e.getValue());
            }
        }
    }

    private Map<String, Object> consumerProps() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 2_000);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
        props.put(ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, JsonDeserializer.class);
        props.put(JsonDeserializer.VALUE_DEFAULT_TYPE, QueueEvent.class.getName());
        props.put(JsonDeserializer.USE_TYPE_INFO_HEADERS, false);
        props.put(JsonDeserializer.TRUSTED_PACKAGES, QueueEvent.class.getPackageName());
        return props;
    }
}
