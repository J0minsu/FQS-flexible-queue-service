package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReservationSchedulerTest {

    private static final Instant NOW = Instant.parse("2027-01-20T10:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private QueueRepository queues;
    private QueueRedisRegistry registry;
    private KafkaService kafka;
    private ReservationScheduler scheduler;

    @BeforeEach
    void setUp() {
        queues = mock(QueueRepository.class);
        registry = mock(QueueRedisRegistry.class);
        kafka = mock(KafkaService.class);
        scheduler = new ReservationScheduler(queues, registry, kafka,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), Clock.fixed(NOW, ZoneOffset.UTC));
        when(queues.findQueuesToEnd(any(), any())).thenReturn(List.of());
        when(queues.findQueuesToActivate(any())).thenReturn(List.of());
        when(queues.findQueuesToClose(any())).thenReturn(List.of());
    }

    private Queue queue(long id, QueueStatus status) {
        Queue q = Queue.createReserved(7L, 7L, "q", "hash-" + id, 7_500);
        ReflectionTestUtils.setField(q, "id", id);
        ReflectionTestUtils.setField(q, "status", status);
        return q;
    }

    @Test
    void 시작_시각이_되면_ACTIVE로_바꾸고_Redis와_START_이벤트를_반영한다() {
        Queue reserved = queue(42L, QueueStatus.RESERVED);
        Queue active = queue(42L, QueueStatus.ACTIVE);
        when(queues.findQueuesToActivate(NOW_UTC)).thenReturn(List.of(reserved));
        when(queues.transition(42L, QueueStatus.RESERVED, QueueStatus.ACTIVE, null)).thenReturn(1);
        when(queues.findById(42L)).thenReturn(Optional.of(active));

        scheduler.tick();

        verify(registry).updateStatus(active);
        verify(kafka).startQueueCommand(7L, 42L);
        verify(kafka, never()).endQueueCommand(any(), anyLong());
    }

    @Test
    void 종료_시각이_되면_ENDED로_바꾸고_END_이벤트를_낸다() {
        Queue closing = queue(42L, QueueStatus.CLOSING);
        Queue ended = queue(42L, QueueStatus.ENDED);
        when(queues.findQueuesToEnd(any(), eq(NOW_UTC))).thenReturn(List.of(closing));
        when(queues.transition(42L, QueueStatus.CLOSING, QueueStatus.ENDED, NOW_UTC)).thenReturn(1);
        when(queues.findById(42L)).thenReturn(Optional.of(ended));

        scheduler.tick();

        verify(registry).updateStatus(ended);
        verify(kafka).endQueueCommand(7L, 42L);
    }

    @Test
    void 입장_마감은_Redis만_바꾸고_이벤트는_내지_않는다() {
        Queue active = queue(42L, QueueStatus.ACTIVE);
        Queue closing = queue(42L, QueueStatus.CLOSING);
        when(queues.findQueuesToClose(NOW_UTC)).thenReturn(List.of(active));
        when(queues.transition(42L, QueueStatus.ACTIVE, QueueStatus.CLOSING, null)).thenReturn(1);
        when(queues.findById(42L)).thenReturn(Optional.of(closing));

        scheduler.tick();

        verify(registry).updateStatus(closing);
        verifyNoInteractions(kafka);
    }

    @Test
    void 다른_인스턴스가_먼저_옮겼으면_아무것도_하지_않는다() {
        when(queues.findQueuesToActivate(NOW_UTC)).thenReturn(List.of(queue(42L, QueueStatus.RESERVED)));
        when(queues.transition(anyLong(), any(), any(), any())).thenReturn(0);

        scheduler.tick();

        verifyNoInteractions(registry, kafka);
    }

    @Test
    void 큐_하나가_실패해도_나머지는_처리한다() {
        Queue a = queue(1L, QueueStatus.RESERVED);
        Queue b = queue(2L, QueueStatus.RESERVED);
        when(queues.findQueuesToActivate(NOW_UTC)).thenReturn(List.of(a, b));
        when(queues.transition(anyLong(), eq(QueueStatus.RESERVED), eq(QueueStatus.ACTIVE), isNull())).thenReturn(1);
        when(queues.findById(1L)).thenReturn(Optional.of(queue(1L, QueueStatus.ACTIVE)));
        when(queues.findById(2L)).thenReturn(Optional.of(queue(2L, QueueStatus.ACTIVE)));
        doThrow(new IllegalStateException("redis down")).doNothing().when(registry).updateStatus(any());

        scheduler.tick();

        verify(registry, times(2)).updateStatus(any());
        verify(kafka).startQueueCommand(7L, 2L);
    }
}
