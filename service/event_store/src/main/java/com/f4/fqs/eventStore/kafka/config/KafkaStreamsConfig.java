package com.f4.fqs.eventStore.kafka.config;


import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.kafka_common.exception.StoreErrorCode;
import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.util.CommonConstraints;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.EventSourcingExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.*;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.ForeachAction;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Produced;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.support.serializer.JsonSerde;

import java.time.Duration;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;

@Slf4j
@Configuration
@EnableKafkaStreams
@RequiredArgsConstructor
public class KafkaStreamsConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String SERVER;

    private final KafkaAdmin kafkaAdmin;
    private final EventSourcingExecutor executor;
    private Set<String> topics = new HashSet<>();

    /**
     * 모든 큐 이벤트가 모이는 토픽. 앱이 뜰 때 KafkaAdmin 이 없으면 만들어요.
     * 보존 3일(결정 로그)은 Redis 복구 때 되돌릴 수 있는 기간이기도 해요.
     */
    @Bean
    public NewTopic queueEventsTopic(@Value("${fqs.kafka.queue-events.partitions:3}") int partitions,
                                     @Value("${fqs.kafka.queue-events.replicas:1}") short replicas) {
        return TopicBuilder.name(CommonConstraints.QUEUE_EVENTS_TOPIC)
                .partitions(partitions)
                .replicas(replicas)
                .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(Duration.ofDays(3).toMillis()))
                .build();
    }

    @Bean
    public Topology topology(StreamsBuilder streamsBuilder) {
        return streamsBuilder.build();
    }

    @Bean
    public KStream<String, QueueEvent> queueCommandKStream(StreamsBuilder streamsBuilder) {

        try (final AdminClient adminClient = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            topics.addAll(adminClient.listTopics().names().get());
        } catch (InterruptedException|ExecutionException e) {
            throw new BusinessException(StoreErrorCode.FAILED_SEND_EVENT);
        }

        Consumed<String, QueueEvent> queueCommandConsumed = Consumed.with(Serdes.String(), new JsonSerde<>(QueueEvent.class));

        KStream<String, QueueEvent> stream = streamsBuilder.stream(
                CommonConstraints.QUEUE_EVENTS_TOPIC,
                queueCommandConsumed
        );

        // 큐별 토픽(이름 = queueId)으로 다시 나눠 보내는 건 기존 replay API 를 유지하려는 임시 구조예요.
        // fqs.queue-events 가 이미 큐 키로 파티셔닝되어 있어서, 이벤트 저장소 재작성(E4) 때 없앨 예정이에요.
        stream.foreach(
                (k, v) -> {
                String queueTopic = String.valueOf(v.queueId());
                if(!topics.contains(queueTopic)) {
                    log.info("request create new topic :: {} ", queueTopic);
                    kafkaAdmin.setAutoCreate(true);
                    kafkaAdmin.createOrModifyTopics(new NewTopic(queueTopic, 1, (short) 1));
                    topics.add(queueTopic);
                }
                // 실패는 EventSourcingExecutor 에서 로그로 남긴다. 여기서 에러 핸들러를 달아
                // Reactor 의 onErrorDropped 경고로 새지 않게 한다.
                executor.divideEvent(queueTopic, v)
                        .subscribe(null, e -> { });
            }
        );

        return stream;

    }

}
