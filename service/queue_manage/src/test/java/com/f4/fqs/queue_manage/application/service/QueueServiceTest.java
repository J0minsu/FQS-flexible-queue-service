package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.application.response.CreateQueueResponse;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode;
import com.f4.fqs.queue_manage.presentation.request.CreateQueueRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class QueueServiceTest {

    private QueueRepository repository;
    private QueueRedisRegistry registry;
    private KafkaService kafkaService;
    private QueueService service;

    @BeforeEach
    void setUp() {
        repository = mock(QueueRepository.class);
        registry = mock(QueueRedisRegistry.class);
        kafkaService = mock(KafkaService.class);
        service = new QueueService(repository, registry, kafkaService);
        when(repository.save(any(Queue.class))).thenAnswer(inv -> {
            Queue queue = inv.getArgument(0);
            ReflectionTestUtils.setField(queue, "id", 42L);
            return queue;
        });
    }

    @Test
    void 큐를_만들면_해시만_저장하고_Redis에_등록하고_START_이벤트를_발행한다() {
        CreateQueueResponse response = service.createQueue(new CreateQueueRequest("콘서트", null), 7L, 7L);

        ArgumentCaptor<Queue> saved = ArgumentCaptor.forClass(Queue.class);
        verify(repository).save(saved.capture());
        Queue queue = saved.getValue();

        assertThat(response.queueId()).isEqualTo(42L);
        assertThat(response.secretKey()).hasSizeGreaterThanOrEqualTo(43);
        assertThat(queue.getSecretKeyHash()).isEqualTo(QueueRedisKeys.sha256Hex(response.secretKey()));
        assertThat(queue.getSecretKeyHash()).isNotEqualTo(response.secretKey());
        assertThat(queue.getStatus()).isEqualTo(QueueStatus.ACTIVE);
        assertThat(queue.getMaxWaiting()).isEqualTo(CreateQueueRequest.DEFAULT_MAX_WAITING);
        assertThat(queue.getTenantId()).isEqualTo(7L);
        verify(registry).register(queue);
        verify(kafkaService).startQueueCommand(7L, 42L);
    }

    @Test
    void secretKey는_매번_다르다() {
        assertThat(QueueService.generateSecretKey()).isNotEqualTo(QueueService.generateSecretKey());
    }

    @Test
    void 큐를_닫으면_ENDED로_바꾸고_Redis에_반영하고_END_이벤트를_발행한다() {
        Queue queue = existingQueue(1L, 7L);

        var response = service.closeQueue(1L, 7L);

        assertThat(response.status()).isEqualTo(QueueStatus.ENDED);
        assertThat(response.endedAt()).isNotNull();
        verify(registry).updateStatus(queue);
        verify(kafkaService).endQueueCommand(7L, 1L);
        verify(kafkaService, never()).startQueueCommand(any(), anyLong());
    }

    @Test
    void 다른_tenant의_큐는_없는_큐로_응답한다() {
        existingQueue(1L, 7L);

        assertThatThrownBy(() -> service.closeQueue(1L, 8L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.QUEUE_NOT_FOUND);
        verifyNoInteractions(registry, kafkaService);
    }

    @Test
    void 이미_닫힌_큐는_다시_닫을_수_없다() {
        existingQueue(1L, 7L);
        service.closeQueue(1L, 7L);

        assertThatThrownBy(() -> service.closeQueue(1L, 7L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.INVALID_QUEUE_STATUS_TRANSITION);
        verify(kafkaService, times(1)).endQueueCommand(7L, 1L);
    }

    private Queue existingQueue(long id, long tenantId) {
        Queue queue = Queue.createShared(tenantId, tenantId, "q", "hash-" + id, 100);
        ReflectionTestUtils.setField(queue, "id", id);
        when(repository.findById(id)).thenReturn(Optional.of(queue));
        return queue;
    }
}
