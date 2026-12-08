package com.f4.fqs.commons.reactive_kafka.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.metric.EventPublishMetrics;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EventSourcingExecutorTest {

    private final QueueEvent command =
            QueueEvent.addQueue(7L, 42L, UUID.randomUUID(), 1L);

    private final EventPublishMetrics metrics = new EventPublishMetrics(null);

    /** send() 가 돌려준 Mono 가 실제로 구독(=발행)됐는지 기록하는 가짜 프로듀서 */
    static class RecordingProducer implements ProducerService {
        final List<String> sentTopics = new ArrayList<>();
        final List<String> sentKeys = new ArrayList<>();
        Mono<Void> result = Mono.empty();

        @Override
        public Mono<Void> send(String topic, String key, QueueEvent message) {
            return Mono.defer(() -> {
                sentTopics.add(topic);
                sentKeys.add(key);
                return result;
            });
        }
    }

    @Test
    void createEvent를_구독하면_큐_이벤트_토픽에_큐_키로_실제_발행된다() {
        RecordingProducer producer = new RecordingProducer();
        EventSourcingExecutor executor = new EventSourcingExecutor(producer, Duration.ofSeconds(1), metrics);

        StepVerifier.create(executor.createEvent(command)).verifyComplete();

        // 이전 구현에서는 send() 의 Mono 를 버려서 이 목록이 비어 있었다.
        assertThat(producer.sentTopics).containsExactly("fqs.queue-events");
        assertThat(producer.sentKeys).containsExactly("7:42");
        assertThat(metrics.failureCount()).isZero();
    }

    @Test
    void 구독하기_전에는_발행하지_않는다() {
        RecordingProducer producer = new RecordingProducer();
        EventSourcingExecutor executor = new EventSourcingExecutor(producer, Duration.ofSeconds(1), metrics);

        executor.createEvent(command);

        assertThat(producer.sentTopics).isEmpty();
    }

    @Test
    void createEvent는_발행이_실패해도_요청을_실패시키지_않는다() {
        RecordingProducer producer = new RecordingProducer();
        producer.result = Mono.error(new IllegalStateException("broker down"));
        EventSourcingExecutor executor = new EventSourcingExecutor(producer, Duration.ofSeconds(1), metrics);

        StepVerifier.create(executor.createEvent(command)).verifyComplete();
        assertThat(producer.sentTopics).containsExactly("fqs.queue-events");
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void createEvent는_브로커가_응답하지_않아도_타임아웃_후_끝난다() {
        RecordingProducer producer = new RecordingProducer();
        producer.result = Mono.never();
        EventSourcingExecutor executor = new EventSourcingExecutor(producer, Duration.ofMillis(200), metrics);

        StepVerifier.create(executor.createEvent(command))
                .expectComplete()
                .verify(Duration.ofSeconds(2));
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void divideEvent는_큐별_토픽으로_발행하고_실패를_전달한다() {
        RecordingProducer producer = new RecordingProducer();
        EventSourcingExecutor executor = new EventSourcingExecutor(producer, Duration.ofSeconds(1), metrics);

        StepVerifier.create(executor.divideEvent("queue-a", command)).verifyComplete();
        assertThat(producer.sentTopics).containsExactly("queue-a");

        producer.result = Mono.error(new IllegalStateException("broker down"));
        StepVerifier.create(executor.divideEvent("queue-a", command))
                .expectError(IllegalStateException.class)
                .verify();
    }
}
