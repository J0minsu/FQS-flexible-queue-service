package com.f4.fqs.commons.reactive_kafka.kafka.producer;

import com.f4.fqs.commons.domain.util.CommonConstraints;
import com.f4.fqs.commons.kafka_common.message.QueueCommand;
import lombok.extern.slf4j.Slf4j;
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

    public EventSourcingExecutor(ProducerService producerService,
                                 @Value("${fqs.event.publish-timeout:2s}") Duration publishTimeout) {
        this.producerService = producerService;
        this.publishTimeout = publishTimeout;
    }

    /**
     * 큐 서버의 요청 처리 경로(진입/소비)에서 쓰는 발행.
     * <p>
     * 대기열의 실제 상태는 Redis 가 기준이고 이벤트는 기록 용도이므로, 발행이 실패하거나 시간 안에 끝나지 않아도
     * 에러를 전파하지 않고 로그만 남긴다. (이미 Redis 에서 꺼낸 사용자를 Kafka 장애 때문에 500 으로 잃어버리지 않게 하기 위함)
     */
    public Mono<Void> createEvent(QueueCommand queueCommand) {
        return publish(CommonConstraints.EVENT, queueCommand)
                .onErrorResume(e -> Mono.empty());
    }

    /**
     * event_store 가 큐별 토픽으로 다시 나눠 보낼 때 쓰는 발행. 실패를 호출자에게 그대로 전달한다.
     */
    public Mono<Void> divideEvent(String topicName, QueueCommand queueCommand) {
        return publish(topicName, queueCommand);
    }

    private Mono<Void> publish(String topic, QueueCommand command) {
        return Mono.defer(() -> producerService.send(topic, command))
                .timeout(publishTimeout)
                .doOnSuccess(ignored -> log.debug("Published event to [{}] :: {}", topic, command))
                .doOnError(e -> log.error("Failed to publish event to [{}] :: {} / cause: {}",
                        topic, command, e.toString()));
    }
}
