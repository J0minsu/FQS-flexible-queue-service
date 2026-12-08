package com.f4.fqs.commons.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.metric.EventPublishMetrics;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class EventSourcingExecutorTest {

    private final EventPublishMetrics metrics = new EventPublishMetrics(null);
    private final List<String> sent = new ArrayList<>();

    private EventSourcingExecutor executorReturning(CompletableFuture<Void> result) {
        return new EventSourcingExecutor((topic, key, message) -> {
            sent.add(topic + "|" + key + "|" + message.eventType());
            return result;
        }, metrics);
    }

    @Test
    void 큐_이벤트_토픽에_큐_키로_보낸다() throws Exception {
        executorReturning(CompletableFuture.completedFuture(null))
                .createEvent(QueueEvent.startQueue(7L, 42L))
                .get(1, TimeUnit.SECONDS);

        assertThat(sent).containsExactly("fqs.queue-events|7:42|START_QUEUE");
        assertThat(metrics.failureCount()).isZero();
    }

    @Test
    void 브로커가_거절하면_실패_지표가_오르고_호출자에게는_예외를_던지지_않는다() throws Exception {
        // 이전 구현은 send 결과를 버려서 이 실패를 아무도 몰랐어요 (E9).
        CompletableFuture<Void> done = executorReturning(CompletableFuture.failedFuture(new IllegalStateException("broker down")))
                .createEvent(QueueEvent.endQueue(7L, 42L));

        done.get(1, TimeUnit.SECONDS);
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void 결과를_기다리지_않고_바로_돌아온다() {
        CompletableFuture<Void> pending = new CompletableFuture<>();
        CompletableFuture<Void> done = executorReturning(pending).createEvent(QueueEvent.startQueue(7L, 42L));

        assertThat(done).isNotDone();
        pending.completeExceptionally(new IllegalStateException("late failure"));
        assertThat(done).succeedsWithin(Duration.ofSeconds(1));
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }

    @Test
    void 보내기_전에_예외가_나도_실패로_기록한다() throws Exception {
        EventSourcingExecutor executor = new EventSourcingExecutor((topic, key, message) -> {
            throw new IllegalStateException("serializer");
        }, metrics);

        executor.createEvent(QueueEvent.startQueue(null, 42L)).get(1, TimeUnit.SECONDS);
        assertThat(metrics.failureCount()).isEqualTo(1.0);
    }
}
