package com.f4.fqs.queue.application.service;

import com.f4.fqs.commons.kafka_common.message.EventType;
import com.f4.fqs.commons.kafka_common.message.QueueCommand;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.EventSourcingExecutor;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.ProducerService;
import com.f4.fqs.queue.redis.service.RedisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QueueServiceEventTest {

    private final List<QueueCommand> published = new CopyOnWriteArrayList<>();
    private RedisService redisService;
    private QueueService queueService;

    @BeforeEach
    void setUp() {
        redisService = mock(RedisService.class);
        // 뒤쪽 사용자의 발행이 먼저 끝나도록 지연을 거꾸로 준다 (응답 순서 유지 확인용)
        ProducerService producer = (topic, message) -> Mono.delay(Duration.ofMillis(published.size() % 2 == 0 ? 50 : 1))
                .doOnSubscribe(s -> published.add(message))
                .then();
        queueService = new QueueService(redisService, new EventSourcingExecutor(producer, Duration.ofSeconds(1)));
        ReflectionTestUtils.setField(queueService, "SERVICE_NAME", "queue-a");
    }

    @Test
    void 대기열에_들어가면_ADD_QUEUE_이벤트가_발행된다() {
        when(redisService.lineUp(any())).thenReturn(Mono.just(true));

        String userId = queueService.createUserIdAndAddOnQueue().block();

        assertThat(published).hasSize(1);
        assertThat(published.get(0).eventType()).isEqualTo(EventType.ADD_QUEUE);
        assertThat(published.get(0).userId().toString()).isEqualTo(userId);
        assertThat(published.get(0).serviceName()).isEqualTo("queue-a");
    }

    @Test
    void 꺼낸_사용자마다_CONSUME_QUEUE_이벤트가_발행되고_응답은_대기열_순서를_유지한다() {
        List<String> users = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        when(redisService.consume(anyInt())).thenReturn(Mono.just(users));

        List<String> result = queueService.consume(3).block();

        assertThat(result).containsExactlyElementsOf(users);
        assertThat(published).hasSize(3)
                .allMatch(c -> c.eventType() == EventType.CONSUME_QUEUE);
    }
}
