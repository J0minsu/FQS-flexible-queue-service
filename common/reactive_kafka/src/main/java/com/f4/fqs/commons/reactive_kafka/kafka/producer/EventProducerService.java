package com.f4.fqs.commons.reactive_kafka.kafka.producer;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.kafka_common.exception.StoreErrorCode;
import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.reactive.ReactiveKafkaProducerTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Slf4j
@Service
@RequiredArgsConstructor
public final class EventProducerService implements ProducerService {

    private final ReactiveKafkaProducerTemplate<String, QueueEvent> producer;

    @Override
    public Mono<Void> send(String topic, String key, QueueEvent message) {

        return producer.send(topic, key, message)
                .flatMap(result -> result.exception() == null
                        ? Mono.<Void>empty()
                        : Mono.error(result.exception()))
                .onErrorMap(e -> !(e instanceof BusinessException),
                        e -> new BusinessException(StoreErrorCode.FAILED_SEND_EVENT, e));
    }

}
