package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.message.QueueEvent;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

class ReactiveQueueEventPublisherTest {

    private final QueueEvent event = QueueEvent.addQueue(7L, 42L, UUID.randomUUID(), 1L);
    private final EventPublishMetrics metrics = new EventPublishMetrics(null);

    /** send 가 실제로 불렸는지(= 구독됐는지) 기록하는 가짜 전송기 */
    static class RecordingSender implements EventSender {
        final List<String> topics = new ArrayList<>();
        final List<String> keys = new ArrayList<>();
        final List<String> threads = new ArrayList<>();
        CompletableFuture<Void> result = CompletableFuture.completedFuture(null);

        @Override
        public CompletableFuture<Void> send(String topic, String key, QueueEvent message) {
            topics.add(topic);
            keys.add(key);
            threads.add(Thread.currentThread().getName());
            return result;
        }
    }

    private ReactiveQueueEventPublisher publisher(RecordingSender sender, Duration timeout) {
        return new ReactiveQueueEventPublisher(new QueueEventPublisher(sender, metrics), timeout);
    }

    @Test
    void 구독하면_큐_이벤트_토픽에_큐_키로_발행된다() {
        RecordingSender sender = new RecordingSender();

        StepVerifier.create(publisher(sender, Duration.ofSeconds(1)).publishBestEffort(event)).verifyComplete();

        assertThat(sender.topics).containsExactly("fqs.queue-events");
        assertThat(sender.keys).containsExactly("7:42");
        assertThat(metrics.successCount()).isEqualTo(1.0);
    }

    @Test
    void 구독하기_전에는_발행하지_않는다() {
        RecordingSender sender = new RecordingSender();

        publisher(sender, Duration.ofSeconds(1)).publishBestEffort(event);

        assertThat(sender.topics).isEmpty();
    }

    @Test
    void 이벤트_루프가_아닌_boundedElastic_스레드에서_보낸다() {
        RecordingSender sender = new RecordingSender();

        StepVerifier.create(publisher(sender, Duration.ofSeconds(1)).publish(event)).verifyComplete();

        // send() 가 max.block.ms 동안 멈춰도 Netty 이벤트 루프를 붙잡지 않아요.
        assertThat(sender.threads).allMatch(name -> name.startsWith("boundedElastic"));
    }

    @Test
    void publishBestEffort는_발행이_실패해도_요청을_실패시키지_않는다() {
        RecordingSender sender = new RecordingSender();
        sender.result = CompletableFuture.failedFuture(new IllegalStateException("broker down"));

        StepVerifier.create(publisher(sender, Duration.ofSeconds(1)).publishBestEffort(event)).verifyComplete();
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void publish는_실패를_원래_예외로_전달한다() {
        RecordingSender sender = new RecordingSender();
        sender.result = CompletableFuture.failedFuture(new IllegalStateException("broker down"));

        StepVerifier.create(publisher(sender, Duration.ofSeconds(1)).publishTo("queue-a", event))
                .expectError(IllegalStateException.class)
                .verify(Duration.ofSeconds(2));
        assertThat(sender.topics).containsExactly("queue-a");
    }

    @Test
    void 브로커가_늦으면_타임아웃으로_끝나고_지표는_실제_결과로_남는다() {
        RecordingSender sender = new RecordingSender();
        CompletableFuture<Void> late = new CompletableFuture<>();
        sender.result = late;
        ReactiveQueueEventPublisher publisher = publisher(sender, Duration.ofMillis(200));

        StepVerifier.create(publisher.publishBestEffort(event)).expectComplete().verify(Duration.ofSeconds(2));
        StepVerifier.create(publisher.publish(event)).expectError(java.util.concurrent.TimeoutException.class).verify(Duration.ofSeconds(2));
        assertThat(metrics.failureCount()).isZero(); // 아직 브로커 결과를 모르니 실패로 세지 않아요.

        late.complete(null); // 늦었지만 도착
        assertThat(metrics.successCount()).isEqualTo(2.0);
        assertThat(metrics.failureCount()).isZero();
    }
}
