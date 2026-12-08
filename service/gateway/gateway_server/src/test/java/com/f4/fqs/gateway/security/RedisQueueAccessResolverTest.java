package com.f4.fqs.gateway.security;

import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueTier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.ReactiveRedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 실제 Redis 가 필요한 테스트. localhost:6379 에 Redis 가 없으면 건너뛰어요. DB 15 번을 써요. */
class RedisQueueAccessResolverTest {

    private static LettuceConnectionFactory factory;
    private static ReactiveStringRedisTemplate redis;
    private static RedisQueueAccessResolver resolver;

    @BeforeAll
    static void setUp() {
        factory = new LettuceConnectionFactory(
                System.getenv().getOrDefault("REDIS_HOST", "localhost"),
                Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
        factory.setDatabase(15);
        factory.afterPropertiesSet();
        boolean available;
        try {
            ReactiveRedisConnection connection = factory.getReactiveConnection();
            available = "PONG".equals(connection.ping().block(Duration.ofSeconds(2)));
        } catch (Exception e) {
            available = false;
        }
        assumeTrue(available, "Redis is not available");
        redis = new ReactiveStringRedisTemplate(factory);
        resolver = new RedisQueueAccessResolver(redis);
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void flush() {
        redis.execute(c -> c.serverCommands().flushDb()).blockLast();
    }

    private static void issue(String secretKey, long queueId, String tier, String endpoint) {
        redis.<String, String>opsForHash().putAll(QueueRedisKeys.secret(secretKey), Map.of(
                "queueId", String.valueOf(queueId), "tenantId", "7", "tier", tier,
                "status", "ACTIVE", "endpoint", endpoint)).block();
    }

    @Test
    void 자기_큐에만_권한이_있고_큐_정보를_돌려준다() {
        issue("key-a", 10, "SHARED", "");

        QueueAccess access = resolver.resolve("key-a", 10).block();
        assertThat(access).isEqualTo(new QueueAccess(10, "7", QueueTier.SHARED, ""));
        assertThat(resolver.resolve("key-a", 11).block()).isNull();
        assertThat(resolver.resolve("unknown", 10).block()).isNull();
    }

    @Test
    void 전용_티어는_주소까지_돌려준다() {
        issue("key-d", 20, "DEDICATED", "http://queue.tenant-7.svc:19096");

        QueueAccess access = resolver.resolve("key-d", 20).block();
        assertThat(access.isDedicated()).isTrue();
        assertThat(access.endpoint()).isEqualTo("http://queue.tenant-7.svc:19096");
    }

    @Test
    void Redis에는_secretKey_원문이_키로_쓰이지_않는다() {
        issue("key-a", 10, "SHARED", "");

        assertThat(redis.hasKey("key-a").block()).isFalse();
        assertThat(redis.hasKey("secret:key-a").block()).isFalse();
    }

    @Test
    void 해시가_아닌_값이나_깨진_값은_권한없음이다() {
        redis.opsForValue().set(QueueRedisKeys.secret("key-s"), "10").block();
        issue("key-t", 10, "UNKNOWN_TIER", "");

        assertThat(resolver.resolve("key-s", 10).block()).isNull();
        assertThat(resolver.resolve("key-t", 10).block()).isNull();
    }
}
