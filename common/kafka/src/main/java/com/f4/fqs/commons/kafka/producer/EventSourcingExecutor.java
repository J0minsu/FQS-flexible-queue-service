package com.f4.fqs.commons.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.kafka_common.metric.EventPublishMetrics;
import com.f4.fqs.commons.kafka_common.util.CommonConstraints;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;

/**
 * 블로킹(MVC) 서비스용 큐 이벤트 발행기. 결과를 기다리지 않지만, 끝나면 성공/실패를 로그와 지표로 남겨요.
 * 발행 실패는 호출자(큐 생성/닫기)를 실패시키지 않아요. Redis 와 DB 가 진실이고 이벤트는 기록이에요.
 */
@Slf4j
@Service
public class EventSourcingExecutor {

    private final ProducerService producerService;
    private final EventPublishMetrics metrics;

    @Autowired
    public EventSourcingExecutor(ProducerService producerService, ObjectProvider<MeterRegistry> meterRegistry) {
        this(producerService, new EventPublishMetrics(meterRegistry.getIfAvailable()));
    }

    public EventSourcingExecutor(ProducerService producerService, EventPublishMetrics metrics) {
        this.producerService = producerService;
        this.metrics = metrics;
    }

    /** 발행을 시작하고 바로 돌아와요. 돌려준 future 는 테스트나 기다려야 하는 호출자용이고, 실패해도 정상 완료돼요. */
    public CompletableFuture<Void> createEvent(QueueEvent event) {
        CompletableFuture<Void> sent;
        try {
            sent = producerService.send(CommonConstraints.QUEUE_EVENTS_TOPIC, event.partitionKey(), event);
        } catch (RuntimeException e) {
            sent = CompletableFuture.failedFuture(e);
        }
        return sent.handle((ignored, e) -> {
            if (e == null) {
                metrics.success(event);
                log.debug("Published event :: {}", event);
            } else {
                metrics.failure(event);
                log.error("Failed to publish event :: {} / cause: {}", event, e.toString());
            }
            return null;
        });
    }

}
