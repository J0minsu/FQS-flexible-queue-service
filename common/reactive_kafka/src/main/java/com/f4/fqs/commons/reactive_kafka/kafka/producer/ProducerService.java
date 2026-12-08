package com.f4.fqs.commons.reactive_kafka.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import reactor.core.publisher.Mono;

public interface ProducerService {

    Mono<Void> send(String topic, String key, QueueEvent message);

}
