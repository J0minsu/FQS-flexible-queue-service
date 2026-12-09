package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.KafkaTopics;
import com.f4.fqs.commons.kafka.message.QueueEvent;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.CompletableFuture;

/**
 * 큐 이벤트 발행기. 발행 로직(토픽과 키 정하기, 지표, 로그)은 여기 한 곳에만 있어요.
 * 리액티브 서비스는 {@link ReactiveQueueEventPublisher} 가 이걸 {@code Mono} 로 감싸서 써요.
 * <p>
 * 어떤 메서드도 결과를 기다리지(block) 않아요. 돌려준 future 는 브로커 ack 때 완료돼요.
 */
@Slf4j
public class QueueEventPublisher {

    private final EventSender sender;
    private final EventPublishMetrics metrics;

    public QueueEventPublisher(EventSender sender, EventPublishMetrics metrics) {
        this.sender = sender;
        this.metrics = metrics;
    }

    /**
     * {@code fqs.queue-events} 로 보내고 실패를 그대로 돌려줘요.
     * 아웃박스처럼 "보낸 게 확인된 것만 지우는" 쪽에서 써요.
     */
    public CompletableFuture<Void> publish(QueueEvent event) {
        return publishTo(KafkaTopics.QUEUE_EVENTS, event);
    }

    /**
     * {@link #publish} 와 같지만 실패해도 정상 완료돼요. 실패는 로그와 지표로만 남아요.
     * Redis/DB 가 진실이고 이벤트는 기록이라, 발행 실패로 요청을 실패시키지 않을 때 써요 (결정 로그).
     */
    public CompletableFuture<Void> publishBestEffort(QueueEvent event) {
        return publish(event).exceptionally(e -> null);
    }

    /** 다른 토픽으로 보내요 (event_store 가 큐별 토픽으로 나눠 보낼 때). 키는 같은 큐 키예요. */
    public CompletableFuture<Void> publishTo(String topic, QueueEvent event) {
        Timer.Sample sample = metrics.start();
        CompletableFuture<Void> sent;
        try {
            sent = sender.send(topic, event.partitionKey(), event);
        } catch (RuntimeException e) {
            sent = CompletableFuture.failedFuture(e);
        }
        return sent.whenComplete((ignored, error) -> {
            metrics.record(sample, event, error);
            if (error == null) {
                log.debug("Published event to [{}] :: {}", topic, event);
            } else {
                log.error("Failed to publish event to [{}] :: {} / cause: {}",
                        topic, event, EventPublishMetrics.rootCause(error).toString());
            }
        });
    }
}
