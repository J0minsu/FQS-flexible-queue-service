package com.f4.fqs.commons.reactive_kafka.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.metric.EventPublishMetrics;
import com.f4.fqs.commons.kafka_common.util.CommonConstraints;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * 큐 이벤트를 Kafka 로 발행한다.
 * <p>
 * 반환하는 Mono 는 "브로커가 메시지를 받았다(ack)" 시점에 완료된다. 리액티브에서는 구독해야 실행되므로
 * 호출하는 쪽은 반드시 이 Mono 를 체인에 연결(then, flatMap 등)하거나 subscribe 해야 한다.
 * (이전 구현은 send() 가 돌려준 Mono 를 Mono.fromRunnable 안에서 버려서 이벤트가 한 건도 발행되지 않았다.)
 */
@Slf4j
@Service
public class EventSourcingExecutor {

    private final ProducerService producerService;
    private final Duration publishTimeout;
    private final EventPublishMetrics metrics;

    @Autowired
    public EventSourcingExecutor(ProducerService producerService,
                                 @Value("${fqs.event.publish-timeout:2s}") Duration publishTimeout,
                                 ObjectProvider<MeterRegistry> meterRegistry) {
        this(producerService, publishTimeout, new EventPublishMetrics(meterRegistry.getIfAvailable()));
    }

    public EventSourcingExecutor(ProducerService producerService, Duration publishTimeout, EventPublishMetrics metrics) {
        this.producerService = producerService;
        this.publishTimeout = publishTimeout;
        this.metrics = metrics;
    }

    /**
     * 큐 서버의 요청 처리 경로(진입/소비)에서 쓰는 발행. 토픽 {@code fqs.queue-events}, 키 {@code {tenantId}:{queueId}}.
     * <p>
     * 대기열의 실제 상태는 Redis 가 기준이고 이벤트는 기록 용도이므로, 발행이 실패하거나 시간 안에 끝나지 않아도
     * 에러를 전파하지 않고 로그와 실패 지표만 남긴다. (이미 Redis 에서 꺼낸 사용자를 Kafka 장애 때문에 500 으로 잃어버리지 않게 하기 위함)
     */
    public Mono<Void> createEvent(QueueEvent event) {
        return publish(CommonConstraints.QUEUE_EVENTS_TOPIC, event)
                .onErrorResume(e -> Mono.empty());
    }

    /**
     * {@link #createEvent} 와 같은 토픽과 키로 보내지만 실패를 호출자에게 그대로 전달해요.
     * 아웃박스처럼 "보낸 게 확인된 것만 지우는" 쪽에서 써요.
     */
    public Mono<Void> publishQueueEvent(QueueEvent event) {
        return publish(CommonConstraints.QUEUE_EVENTS_TOPIC, event);
    }

    /**
     * event_store 가 큐별 토픽으로 다시 나눠 보낼 때 쓰는 발행. 실패를 호출자에게 그대로 전달한다.
     */
    public Mono<Void> divideEvent(String topicName, QueueEvent event) {
        return publish(topicName, event);
    }

    private Mono<Void> publish(String topic, QueueEvent event) {
        return Mono.defer(() -> producerService.send(topic, event.partitionKey(), event))
                .timeout(publishTimeout)
                .doOnSuccess(ignored -> {
                    metrics.success(event);
                    log.debug("Published event to [{}] :: {}", topic, event);
                })
                .doOnError(e -> {
                    metrics.failure(event);
                    log.error("Failed to publish event to [{}] :: {} / cause: {}", topic, event, e.toString());
                });
    }
}
