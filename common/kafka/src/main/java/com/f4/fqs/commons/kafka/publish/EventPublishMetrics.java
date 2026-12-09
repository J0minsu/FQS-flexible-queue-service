package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.message.QueueEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 이벤트 발행 결과와 걸린 시간. 지표 하나({@code fqs.events.publish}, Timer)로 횟수와 지연을 같이 남겨요.
 * <p>
 * Prometheus 에서는 이렇게 보여요.
 * <ul>
 *   <li>{@code fqs_events_publish_seconds_count{type,result,exception}}: 발행 횟수. {@code result="failure"} 가 실패 수</li>
 *   <li>{@code fqs_events_publish_seconds_bucket{le=...}}: 브로커 ack 까지 걸린 시간 분포 (SLO 버킷 몇 개만)</li>
 *   <li>{@code fqs_events_publish_seconds_max}: 최근 가장 느렸던 발행</li>
 * </ul>
 * 발행이 실패해도 큐 요청은 성공시키기 때문에(결정 로그) 실패를 알아챌 방법은 이 지표와 로그뿐이에요.
 * {@code exception} 태그는 원인 예외의 클래스 이름이라 "브로커가 죽었나(TimeoutException), 메시지가 잘못됐나
 * (SerializationException)"를 대시보드에서 바로 나눠 볼 수 있어요. 값 종류가 몇 개뿐이라 카디널리티 걱정은 없어요.
 */
public class EventPublishMetrics {

    public static final String METRIC_NAME = "fqs.events.publish";

    private static final Duration[] SLO = {
            Duration.ofMillis(10), Duration.ofMillis(50), Duration.ofMillis(100),
            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(5)
    };

    private final MeterRegistry registry;

    public EventPublishMetrics(MeterRegistry registry) {
        this.registry = registry == null ? new SimpleMeterRegistry() : registry;
    }

    public Timer.Sample start() {
        return Timer.start(registry);
    }

    /** @param error 성공이면 null */
    public void record(Timer.Sample sample, QueueEvent event, Throwable error) {
        sample.stop(timer(event, error));
    }

    public double failureCount() {
        return count("failure");
    }

    public double successCount() {
        return count("success");
    }

    private double count(String result) {
        return registry.find(METRIC_NAME).tag("result", result).timers().stream()
                .mapToDouble(Timer::count).sum();
    }

    private Timer timer(QueueEvent event, Throwable error) {
        return Timer.builder(METRIC_NAME)
                .description("큐 이벤트 Kafka 발행 결과와 브로커 ack 까지 걸린 시간")
                .tag("type", event == null || event.eventType() == null ? "UNKNOWN" : event.eventType().name())
                .tag("result", error == null ? "success" : "failure")
                .tag("exception", error == null ? "none" : rootCause(error).getClass().getSimpleName())
                .serviceLevelObjectives(SLO)
                .register(registry);
    }

    static Throwable rootCause(Throwable e) {
        Throwable current = e;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
