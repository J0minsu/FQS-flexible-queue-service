package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.gateway_domain.domain.ApiRoute;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.docker.DockerService;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
class QueueServiceCloseTest {

    @Test
    void 큐를_닫으면_END_QUEUE_이벤트를_발행한다() {
        QueueRepository repository = mock(QueueRepository.class);
        KafkaService kafkaService = mock(KafkaService.class);
        QueueService service = new QueueService(
                repository,
                mock(StringRedisTemplate.class),
                (RedisTemplate<String, ApiRoute>) mock(RedisTemplate.class),
                mock(DockerService.class),
                mock(PortManager.class),
                mock(RestTemplate.class),
                kafkaService);

        Queue queue = mock(Queue.class);
        when(queue.getId()).thenReturn(1L);
        when(queue.getUserId()).thenReturn(7L);
        when(queue.getName()).thenReturn("queue-a");
        when(queue.getSecretKey()).thenReturn("secret-a");
        when(repository.findById(1L)).thenReturn(Optional.of(queue));

        service.closeQueue(1L, 7L);

        verify(kafkaService).endQueueCommand("queue-a");
        verify(kafkaService, never()).startQueueCommand(anyString());
    }
}
