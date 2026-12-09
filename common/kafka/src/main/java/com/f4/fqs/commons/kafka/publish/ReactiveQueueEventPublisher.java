package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.KafkaTopics;
import com.f4.fqs.commons.kafka.message.QueueEvent;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.concurrent.CompletionException;

/**
 * {@link QueueEventPublisher} 의 {@code Mono} 어댑터. WebFlux 서비스(queue, event_store)에서 써요.
 * <p>
 * 리액티브에서는 구독해야 실행돼요. 돌려준 Mono 는 반드시 체인에 연결(then, flatMap)하거나 subscribe 해야 해요.
 * (예전 구현은 Mono 를 버려서 이벤트가 하나도 안 나갔어요.)
 * <ul>
 *   <li><b>스레드:</b> 프로듀서 {@code send} 는 브로커 메타데이터가 없으면 {@code max.block.ms} 동안 멈춰요. Netty 이벤트 루프를
 *       붙잡지 않게 {@code boundedElastic} 에서 호출해요.</li>
 *   <li><b>타임아웃:</b> 요청 경로가 브로커 때문에 늘어지지 않게 {@code publishTimeout} 이 지나면 Mono 는 끝내요.
 *       하지만 Kafka 로 이미 넘어간 메시지는 취소되지 않아서, 지표는 Mono 가 아니라 실제 브로커 결과로 남아요.
 *       그래서 "타임아웃 났지만 사실은 도착한" 이벤트를 실패로 세지 않아요.</li>
 * </ul>
 */
public class ReactiveQueueEventPublisher {

    private final QueueEventPublisher delegate;
    private final Duration publishTimeout;
    private final Scheduler sendScheduler;

    public ReactiveQueueEventPublisher(QueueEventPublisher delegate, Duration publishTimeout) {
        this(delegate, publishTimeout, Schedulers.boundedElastic());
    }

    public ReactiveQueueEventPublisher(QueueEventPublisher delegate, Duration publishTimeout, Scheduler sendScheduler) {
        this.delegate = delegate;
        this.publishTimeout = publishTimeout;
        this.sendScheduler = sendScheduler;
    }

    /** 실패(타임아웃 포함)를 그대로 전달해요. 아웃박스 릴레이처럼 성공한 것만 지우는 쪽에서 써요. */
    public Mono<Void> publish(QueueEvent event) {
        return publishTo(KafkaTopics.QUEUE_EVENTS, event);
    }

    /** 실패해도 정상 완료돼요. 큐 서버 요청 경로(진입)에서 써요. 실패는 지표와 로그로만 남아요. */
    public Mono<Void> publishBestEffort(QueueEvent event) {
        return publish(event).onErrorResume(e -> Mono.empty());
    }

    /** 다른 토픽으로 보내고 실패를 전달해요 (event_store 의 큐별 토픽). */
    public Mono<Void> publishTo(String topic, QueueEvent event) {
        // suppressCancel=true: 타임아웃으로 Mono 를 취소해도 future 는 끝까지 가서 지표에 실제 결과가 남아요.
        return Mono.fromFuture(() -> delegate.publishTo(topic, event), true)
                .subscribeOn(sendScheduler)
                .timeout(publishTimeout)
                .onErrorMap(CompletionException.class, e -> e.getCause() == null ? e : e.getCause());
    }
}
