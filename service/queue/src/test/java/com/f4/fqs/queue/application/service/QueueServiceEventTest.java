package com.f4.fqs.queue.application.service;

import com.f4.fqs.commons.kafka.message.EventType;
import com.f4.fqs.commons.kafka.message.QueueEvent;
import com.f4.fqs.commons.kafka.publish.EventPublishMetrics;
import com.f4.fqs.commons.kafka.publish.ReactiveQueueEventPublisher;
import com.f4.fqs.commons.kafka.publish.EventSender;
import com.f4.fqs.commons.kafka.publish.QueueEventPublisher;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import com.f4.fqs.queue.infrastructure.outbox.AdmissionOutboxRelay;
import com.f4.fqs.queue.redis.service.RedisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QueueServiceEventTest {

    private final List<QueueEvent> published = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private RedisService redisService;
    private AdmissionOutboxRelay outboxRelay;
    private QueueService queueService;

    @BeforeEach
    void setUp() {
        redisService = mock(RedisService.class);
        // 뒤쪽 사용자의 발행이 먼저 끝나도록 지연을 거꾸로 준다 (응답 순서 유지 확인용)
        EventSender sender = (topic, key, message) -> {
            long delayMs = published.size() % 2 == 0 ? 50 : 1;
            published.add(message);
            keys.add(topic + "|" + key);
            return CompletableFuture.runAsync(() -> { }, CompletableFuture.delayedExecutor(delayMs, TimeUnit.MILLISECONDS));
        };
        outboxRelay = mock(AdmissionOutboxRelay.class);
        queueService = new QueueService(redisService, new ReactiveQueueEventPublisher(new QueueEventPublisher(sender, new EventPublishMetrics(null)), Duration.ofSeconds(1)), outboxRelay, 1000);
    }

    @Test
    void 대기열에_들어가면_seq가_담긴_ADD_QUEUE_이벤트가_큐_키로_발행된다() {
        when(redisService.lineUp(eq(42L), any())).thenReturn(Mono.just(17L));

        String userId = queueService.createUserIdAndAddOnQueue(7L, 42L).block();

        assertThat(published).hasSize(1);
        QueueEvent event = published.get(0);
        assertThat(event.eventType()).isEqualTo(EventType.ADD_QUEUE);
        assertThat(event.userId().toString()).isEqualTo(userId);
        assertThat(event.tenantId()).isEqualTo(7L);
        assertThat(event.queueId()).isEqualTo(42L);
        assertThat(event.seq()).isEqualTo(17L);
        assertThat(event.eventId()).isNotNull();
        assertThat(event.occurredAt()).isNotNull();
        assertThat(keys).containsExactly("fqs.queue-events|7:42");
    }

    @Test
    void 진입이_거절되면_이벤트를_발행하지_않는다() {
        when(redisService.lineUp(eq(42L), any()))
                .thenReturn(Mono.error(new BusinessException(QueueErrorCode.QUEUE_FULL)));

        assertThatThrownBy(() -> queueService.createUserIdAndAddOnQueue(7L, 42L).block())
                .isInstanceOf(BusinessException.class);
        assertThat(published).isEmpty();
    }

    @Test
    void 한_번에_꺼낼_수_있는_인원을_넘으면_거절한다() {
        assertThatThrownBy(() -> queueService.consume(7L, 42L, 1001).block())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(QueueErrorCode.CONSUME_SIZE_TOO_LARGE);
    }

    @Test
    void 입장은_아웃박스를_바로_한_번_비우고_대기열_순서대로_응답한다() {
        List<String> users = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        when(redisService.consume(eq(7L), eq(42L), anyInt())).thenReturn(Mono.just(users));
        when(outboxRelay.drain(42L)).thenReturn(Mono.just(3));

        List<String> result = queueService.consume(7L, 42L, 3).block();

        assertThat(result).containsExactlyElementsOf(users);
        verify(outboxRelay).drain(42L);
        // 입장 이벤트는 아웃박스가 보내요. 서비스가 따로 보내면 두 번 나가요.
        assertThat(published).isEmpty();
    }

    @Test
    void 아무도_꺼내지_않았으면_아웃박스를_건드리지_않는다() {
        when(redisService.consume(eq(7L), eq(42L), anyInt())).thenReturn(Mono.just(List.of()));

        assertThat(queueService.consume(7L, 42L, 3).block()).isEmpty();
        verifyNoInteractions(outboxRelay);
    }
}
