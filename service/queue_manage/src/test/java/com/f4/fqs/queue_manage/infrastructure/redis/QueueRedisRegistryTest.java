package com.f4.fqs.queue_manage.infrastructure.redis;

import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.domain.model.Queue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 실제 Redis 로 키 형식을 검증해요. localhost:6379 에 Redis 가 없으면 건너뛰어요. DB 15 번을 써요. */
class QueueRedisRegistryTest {

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static QueueRedisRegistry registry;

    @BeforeAll
    static void setUp() {
        factory = new LettuceConnectionFactory(
                System.getenv().getOrDefault("REDIS_HOST", "localhost"),
                Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
        factory.setDatabase(15);
        factory.afterPropertiesSet();
        boolean available;
        try {
            available = "PONG".equals(factory.getConnection().ping());
        } catch (Exception e) {
            available = false;
        }
        assumeTrue(available, "Redis is not available");
        redis = new StringRedisTemplate(factory);
        registry = new QueueRedisRegistry(redis);
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void flush() {
        redis.execute(connection -> {
            connection.serverCommands().flushDb();
            return null;
        }, true);
    }

    @Test
    void 등록하면_큐_서버용_meta와_게이트웨이용_secret이_생긴다() {
        Queue queue = queue(5L, 7L, "hash-a");

        registry.register(queue);

        assertThat(redis.<String, String>opsForHash().entries(QueueRedisKeys.meta(5)))
                .containsEntry("status", "ACTIVE")
                .containsEntry("maxWaiting", "100")
                .containsEntry("tenantId", "7");
        assertThat(redis.<String, String>opsForHash().entries("secret:hash-a"))
                .containsEntry("queueId", "5")
                .containsEntry("tenantId", "7")
                .containsEntry("tier", "SHARED")
                .containsEntry("status", "ACTIVE");
    }

    @Test
    void 끝나면_secret은_바로_지우고_대기열_키는_만료를_건다() {
        Queue queue = queue(5L, 7L, "hash-a");
        registry.register(queue);
        redis.opsForZSet().add(QueueRedisKeys.waiting(5), "user", 1);

        queue.changeStatus(QueueStatus.ENDED, LocalDateTime.now());
        registry.updateStatus(queue);

        assertThat(redis.hasKey("secret:hash-a")).isFalse();
        assertThat(redis.opsForHash().get(QueueRedisKeys.meta(5), "status")).isEqualTo("ENDED");
        assertThat(redis.getExpire(QueueRedisKeys.meta(5))).isPositive();
        assertThat(redis.getExpire(QueueRedisKeys.waiting(5))).isPositive();
    }

    private static Queue queue(long id, long tenantId, String hash) {
        Queue queue = Queue.createShared(tenantId, tenantId, "q", hash, 100);
        ReflectionTestUtils.setField(queue, "id", id);
        return queue;
    }
}
