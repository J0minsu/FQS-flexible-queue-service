package com.f4.fqs.commons.kafka.config;

import com.f4.fqs.commons.kafka.publish.EventPublishMetrics;
import com.f4.fqs.commons.kafka.publish.EventSender;
import com.f4.fqs.commons.kafka.publish.QueueEventPublisher;
import com.f4.fqs.commons.kafka.publish.ReactiveQueueEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.serializer.JsonSerializer;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

class FqsKafkaAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class, FqsKafkaAutoConfiguration.class))
            // 실제 SpringApplication 처럼 "2s" 같은 문자열을 Duration 으로 바꿀 수 있게 해요.
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withPropertyValues("spring.kafka.bootstrap-servers=localhost:1");

    @Test
    void 의존만_하면_발행기가_뜨고_Reactor가_있으면_Mono_어댑터도_뜬다() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(QueueEventPublisher.class);
            assertThat(context).hasSingleBean(ReactiveQueueEventPublisher.class);
            assertThat(context).hasSingleBean(EventPublishMetrics.class);
            // KafkaTemplate 을 빈으로 내놓지 않아서 Spring Boot 기본 템플릿이 그대로 살아 있어요.
            assertThat(context).hasSingleBean(KafkaTemplate.class);
        });
    }

    @Test
    void Reactor가_없는_MVC_서비스에서는_Mono_어댑터를_만들지_않는다() {
        runner.withClassLoader(new FilteredClassLoader(Mono.class)).run(context -> {
            assertThat(context).hasSingleBean(QueueEventPublisher.class);
            assertThat(context).doesNotHaveBean(ReactiveQueueEventPublisher.class);
        });
    }

    @Test
    void 지표는_애플리케이션의_MeterRegistry로_간다() {
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(EventSender.class, () -> (topic, key, event) -> CompletableFuture.completedFuture(null))
                .run(context -> {
                    context.getBean(QueueEventPublisher.class)
                            .publish(com.f4.fqs.commons.kafka.message.QueueEvent.startQueue(1L, 2L)).get();
                    assertThat(context.getBean(MeterRegistry.class).find(EventPublishMetrics.METRIC_NAME).timer())
                            .isNotNull();
                });
    }

    @Test
    void 프로듀서_설정은_이벤트_계약값으로_덮어쓴다() {
        Map<String, Object> config = FqsKafkaAutoConfiguration.producerConfig(
                Map.of(ProducerConfig.ACKS_CONFIG, "1", ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "x:9092"),
                Duration.ofSeconds(2));

        assertThat(config)
                .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "x:9092")
                .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true)
                .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, 2000)
                .containsEntry(JsonSerializer.ADD_TYPE_INFO_HEADERS, false);
    }
}
