package com.f4.fqs.commons.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;

import java.util.concurrent.CompletableFuture;

public interface ProducerService {

    /** 브로커가 받으면(ack) 완료되고, 실패하면 예외로 완료되는 future 를 돌려줘요. 기다리지(block) 않아요. */
    CompletableFuture<Void> send(String topic, String key, QueueEvent message);

}
