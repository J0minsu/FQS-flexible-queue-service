package com.f4.fqs.commons.kafka.publish;

import com.f4.fqs.commons.kafka.message.QueueEvent;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * {@link KafkaTemplate} 으로 보내는 {@link EventSender}.
 * <p>
 * 블로킹 서비스든 리액티브 서비스든 이 하나를 써요. Kafka 프로듀서의 {@code send} 는 원래 비동기라서
 * 리액티브 쪽은 이걸 {@code Mono} 로 감싸기만 하면 돼요 ({@link ReactiveQueueEventPublisher}).
 * <p>
 * KafkaTemplate 을 빈으로 내놓지 않고 안에 갖고 있어요. 빈으로 내놓으면 Spring Boot 의 기본 KafkaTemplate 이
 * 물러나서({@code @ConditionalOnMissingBean}) 서비스가 따로 쓰는 템플릿 설정과 엉킬 수 있어요.
 */
public class KafkaEventSender implements EventSender, DisposableBean {

    private final DefaultKafkaProducerFactory<String, QueueEvent> producerFactory;
    private final KafkaTemplate<String, QueueEvent> template;

    public KafkaEventSender(Map<String, Object> producerConfig) {
        this.producerFactory = new DefaultKafkaProducerFactory<>(producerConfig);
        this.template = new KafkaTemplate<>(producerFactory);
    }

    @Override
    public CompletableFuture<Void> send(String topic, String key, QueueEvent event) {
        try {
            return template.send(topic, key, event).thenApply(result -> null);
        } catch (RuntimeException e) {
            // 직렬화 실패나 메타데이터 대기 시간 초과(max.block.ms)는 future 가 아니라 바로 예외로 와요.
            return CompletableFuture.failedFuture(e);
        }
    }

    ProducerFactory<String, QueueEvent> producerFactory() {
        return producerFactory;
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}
