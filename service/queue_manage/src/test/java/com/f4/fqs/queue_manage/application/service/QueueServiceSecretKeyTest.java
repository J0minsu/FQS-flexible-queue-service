package com.f4.fqs.queue_manage.application.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class QueueServiceSecretKeyTest {

    private SetOperations<String, String> setOps;
    private QueueService queueService;

    @BeforeEach
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        setOps = mock(SetOperations.class);
        when(redis.opsForSet()).thenReturn(setOps);
        when(setOps.isMember(anyString(), anyString())).thenReturn(false);
        queueService = new QueueService(null, redis, null, null, null, null, null);
    }

    @Test
    void 평문으로_저장된_큐이름을_인정한다() {
        when(setOps.isMember("key-a", "queue-a")).thenReturn(true);

        assertThat(queueService.validateSecretKeyAndQueueName("key-a", "queue-a")).isTrue();
        assertThat(queueService.validateSecretKeyAndQueueName("key-a", "queue-b")).isFalse();
    }

    @Test
    void 예전_JSON_형식으로_저장된_큐이름도_인정한다() {
        when(setOps.isMember("key-a", "\"queue-a\"")).thenReturn(true);

        assertThat(queueService.validateSecretKeyAndQueueName("key-a", "queue-a")).isTrue();
    }

    @Test
    void Redis_오류는_권한없음으로_처리한다() {
        when(setOps.isMember("route:1", "queue-a")).thenThrow(new RuntimeException("WRONGTYPE"));

        assertThat(queueService.validateSecretKeyAndQueueName("route:1", "queue-a")).isFalse();
    }

    @Test
    void 빈_값은_거부한다() {
        assertThat(queueService.validateSecretKeyAndQueueName("", "queue-a")).isFalse();
        assertThat(queueService.validateSecretKeyAndQueueName("key-a", null)).isFalse();
    }
}
