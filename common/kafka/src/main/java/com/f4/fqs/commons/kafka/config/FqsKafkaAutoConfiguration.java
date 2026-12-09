package com.f4.fqs.commons.kafka.config;

import com.f4.fqs.commons.kafka.publish.EventPublishMetrics;
import com.f4.fqs.commons.kafka.publish.EventSender;
import com.f4.fqs.commons.kafka.publish.KafkaEventSender;
import com.f4.fqs.commons.kafka.publish.QueueEventPublisher;
import com.f4.fqs.commons.kafka.publish.ReactiveQueueEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.support.serializer.JsonSerializer;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * {@code common:kafka} 에 의존하면 켜지는 자동 구성. 서비스는 {@code scanBasePackages} 에 이 모듈을 넣지 않아도 돼요.
 * <ul>
 *   <li>항상: {@link EventSender}(KafkaTemplate), {@link QueueEventPublisher}(CompletableFuture), {@link EventPublishMetrics}</li>
 *   <li>Reactor 가 classpath 에 있으면(WebFlux 서비스): {@link ReactiveQueueEventPublisher}(Mono)</li>
 * </ul>
 * 서비스가 같은 타입 빈을 직접 만들면 그쪽이 이겨요 ({@code @ConditionalOnMissingBean}).
 */
@AutoConfiguration(after = KafkaAutoConfiguration.class)
public class FqsKafkaAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public EventPublishMetrics eventPublishMetrics(ObjectProvider<MeterRegistry> meterRegistry) {
        return new EventPublishMetrics(meterRegistry.getIfAvailable());
    }

    /**
     * {@code spring.kafka.producer.*} 설정을 그대로 받고, 이벤트 계약에 필요한 값만 덮어써요.
     */
    @Bean
    @ConditionalOnMissingBean
    public EventSender queueEventSender(KafkaProperties kafkaProperties,
                                        @Value("${fqs.kafka.producer.max-block:2s}") Duration maxBlock) {
        return new KafkaEventSender(producerConfig(kafkaProperties.buildProducerProperties(null), maxBlock));
    }

    /** 테스트와 다른 구성에서도 같은 설정을 쓰도록 열어 둬요. */
    public static Map<String, Object> producerConfig(Map<String, Object> base, Duration maxBlock) {
        Map<String, Object> config = new HashMap<>(base);
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        // 타입 헤더(__TypeId__)에 Java 클래스 이름을 넣지 않아요. 넣으면 패키지를 옮길 때마다(이번처럼) 소비자가 깨져요.
        // 소비자는 모두 QueueEvent 로 고정해서 읽어요.
        config.put(JsonSerializer.ADD_TYPE_INFO_HEADERS, false);
        // 복구(Kafka 재생)가 이 이벤트에 기대므로 리더와 복제본이 모두 받았을 때만 성공으로 봐요.
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        // 브로커를 모를 때 send() 가 호출 스레드를 붙잡는 최대 시간. 기본 60초는 요청 경로에 너무 길어요.
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, (int) maxBlock.toMillis());
        return config;
    }

    @Bean
    @ConditionalOnMissingBean
    public QueueEventPublisher queueEventPublisher(EventSender sender, EventPublishMetrics metrics) {
        return new QueueEventPublisher(sender, metrics);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "reactor.core.publisher.Mono")
    static class ReactivePublisherConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public ReactiveQueueEventPublisher reactiveQueueEventPublisher(
                QueueEventPublisher publisher,
                @Value("${fqs.event.publish-timeout:2s}") Duration publishTimeout) {
            return new ReactiveQueueEventPublisher(publisher, publishTimeout);
        }
    }
}
