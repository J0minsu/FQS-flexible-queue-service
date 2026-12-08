package com.f4.fqs.commons.kafka.producer;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;

@Service
@RequiredArgsConstructor
public final class EventProducerService implements ProducerService {

    private final KafkaTemplate<String, QueueEvent> producer;

    /**
     * 이전 구현은 {@code CompletableFuture.runAsync(() -> producer.send(...))} 로 send 의 결과(future)를 버려서
     * 브로커가 거절해도 아무도 몰랐어요. 이제 결과 future 를 그대로 돌려줘서 호출자가 성공/실패를 볼 수 있어요.
     */
    @Override
    public CompletableFuture<Void> send(String topic, String key, QueueEvent message) {
        try {
            return producer.send(topic, key, message).thenApply(result -> null);
        } catch (RuntimeException e) {
            // 직렬화 실패나 메타데이터 대기 시간 초과는 future 가 아니라 즉시 예외로 올 수 있어요.
            return CompletableFuture.failedFuture(e);
        }
    }

}
