package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.message.QueueEvent;

import java.util.concurrent.CompletableFuture;

/**
 * 브로커로 실제로 보내는 부분. 테스트에서 가짜로 바꾸려고 인터페이스로 뺐어요.
 * <p>
 * 브로커가 받으면(ack) 완료되고, 거절하면 예외로 완료되는 future 를 돌려줘요. 결과를 기다리지는 않지만,
 * 브로커 메타데이터를 아직 모르면 {@code max.block.ms} 동안 호출 스레드를 붙잡을 수 있어요.
 */
@FunctionalInterface
public interface EventSender {

    CompletableFuture<Void> send(String topic, String key, QueueEvent event);
}
