package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.message.QueueEvent;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class QueueEventPublisherTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final EventPublishMetrics metrics = new EventPublishMetrics(registry);
    private final List<String> sent = new ArrayList<>();

    private QueueEventPublisher publisherReturning(CompletableFuture<Void> result) {
        return new QueueEventPublisher((topic, key, event) -> {
            sent.add(topic + "|" + key + "|" + event.eventType());
            return result;
        }, metrics);
    }

    @Test
    void 큐_이벤트_토픽에_큐_키로_보내고_성공을_기록한다() throws Exception {
        publisherReturning(CompletableFuture.completedFuture(null))
                .publish(QueueEvent.startQueue(7L, 42L))
                .get(1, TimeUnit.SECONDS);

        assertThat(sent).containsExactly("fqs.queue-events|7:42|START_QUEUE");
        assertThat(metrics.successCount()).isEqualTo(1.0);
        assertThat(metrics.failureCount()).isZero();
    }

    @Test
    void publish는_실패를_전달하고_원인_예외를_태그로_남긴다() {
        CompletableFuture<Void> done = publisherReturning(CompletableFuture.failedFuture(new TimeoutException("broker down")))
                .publish(QueueEvent.endQueue(7L, 42L));

        assertThat(done).failsWithin(Duration.ofSeconds(1));
        Timer timer = registry.find(EventPublishMetrics.METRIC_NAME)
                .tags("type", "END_QUEUE", "result", "failure", "exception", "TimeoutException").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    void publishBestEffort는_실패해도_정상_완료되고_실패_지표만_오른다() throws Exception {
        publisherReturning(CompletableFuture.failedFuture(new IllegalStateException("broker down")))
                .publishBestEffort(QueueEvent.endQueue(7L, 42L))
                .get(1, TimeUnit.SECONDS);

        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void 결과를_기다리지_않고_바로_돌아온다() {
        CompletableFuture<Void> pending = new CompletableFuture<>();
        CompletableFuture<Void> done = publisherReturning(pending).publishBestEffort(QueueEvent.startQueue(7L, 42L));

        assertThat(done).isNotDone();
        pending.completeExceptionally(new IllegalStateException("late failure"));
        assertThat(done).succeedsWithin(Duration.ofSeconds(1));
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void 보내기_전에_예외가_나도_실패로_기록한다() {
        QueueEventPublisher publisher = new QueueEventPublisher((topic, key, event) -> {
            throw new IllegalStateException("serializer");
        }, metrics);

        assertThat(publisher.publishBestEffort(QueueEvent.startQueue(null, 42L))).succeedsWithin(Duration.ofSeconds(1));
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void publishTo는_지정한_토픽으로_같은_큐_키를_쓴다() {
        publisherReturning(CompletableFuture.completedFuture(null)).publishTo("42", QueueEvent.startQueue(7L, 42L));

        assertThat(sent).containsExactly("42|7:42|START_QUEUE");
    }
}
