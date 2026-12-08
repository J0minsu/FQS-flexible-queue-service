package com.f4.fqs.commons.kafka_common.metric;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 이벤트 발행 결과 카운터. Prometheus 에서는 {@code fqs_events_publish_total{result="failure"}} 로 보여요.
 * <p>
 * 발행이 실패해도 큐 요청은 성공시키기 때문에(결정 로그), 실패를 알아챌 방법은 이 지표와 로그뿐이에요.
 * 복구(Kafka 재생)가 이벤트에 기대므로 실패가 0 이 아니면 알림을 걸어 두는 게 좋아요.
 */
public class EventPublishMetrics {

    public static final String METRIC_NAME = "fqs.events.publish";

    private final MeterRegistry registry;

    public EventPublishMetrics(MeterRegistry registry) {
        this.registry = registry == null ? new SimpleMeterRegistry() : registry;
    }

    public void success(QueueEvent event) {
        counter(event, "success").increment();
    }

    public void failure(QueueEvent event) {
        counter(event, "failure").increment();
    }

    public double failureCount() {
        return registry.find(METRIC_NAME).tag("result", "failure").counters().stream()
                .mapToDouble(Counter::count).sum();
    }

    private Counter counter(QueueEvent event, String result) {
        return Counter.builder(METRIC_NAME)
                .description("큐 이벤트 Kafka 발행 결과")
                .tag("type", event.eventType() == null ? "UNKNOWN" : event.eventType().name())
                .tag("result", result)
                .register(registry);
    }
}
