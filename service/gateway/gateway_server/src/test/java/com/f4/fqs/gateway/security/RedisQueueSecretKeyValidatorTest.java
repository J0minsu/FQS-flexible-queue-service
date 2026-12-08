package com.f4.fqs.gateway.security;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 Redis 가 필요한 테스트. 로컬 Redis(기본 localhost:6379, REDIS_HOST/REDIS_PORT 로 변경 가능)가
 * 없으면 건너뛴다.
 */
class RedisQueueSecretKeyValidatorTest {

    private static LettuceConnectionFactory factory;
    private static ReactiveStringRedisTemplate redis;
    private static RedisQueueSecretKeyValidator validator;

    @BeforeAll
    static void setUp() {
        factory = new LettuceConnectionFactory(
                System.getenv().getOrDefault("REDIS_HOST", "localhost"),
                Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
        factory.afterPropertiesSet();
        redis = new ReactiveStringRedisTemplate(factory);
        boolean available;
        try {
            available = "PONG".equals(((org.springframework.data.redis.connection.ReactiveRedisConnection) factory.getReactiveConnection()).ping().block(Duration.ofSeconds(2)));
        } catch (Exception e) {
            available = false;
        }
        assumeTrue(available, "Redis is not available");
        validator = new RedisQueueSecretKeyValidator(redis);
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) factory.destroy();
    }

    @Test
    void 자기_큐에만_권한이_있다() {
        String key = "test-" + UUID.randomUUID();
        redis.opsForSet().add(key, "queue-a").block();

        assertThat(validator.isAuthorized(key, "queue-a").block()).isTrue();
        assertThat(validator.isAuthorized(key, "queue-b").block()).isFalse();
        assertThat(validator.isAuthorized("unknown-" + key, "queue-a").block()).isFalse();

        redis.delete(key).block();
    }

    @Test
    void 예전_JSON_형식으로_저장된_큐도_인정한다() {
        String key = "test-" + UUID.randomUUID();
        redis.opsForSet().add(key, "\"queue-a\"").block();

        assertThat(validator.isAuthorized(key, "queue-a").block()).isTrue();
        assertThat(validator.isAuthorized(key, "queue-b").block()).isFalse();

        redis.delete(key).block();
    }

    @Test
    void Set이_아닌_아무_Redis_키를_secretKey로_써도_통과하지_못한다() {
        // 예전 구현은 hasKey 만 봤기 때문에 "route:1" 같은 임의의 키 이름도 secretKey 로 통했다.
        String key = "route:test-" + UUID.randomUUID();
        redis.opsForValue().set(key, "{\"uri\":\"lb://queue-a\"}").block();

        assertThat(validator.isAuthorized(key, "queue-a").block()).isFalse();

        redis.delete(key).block();
    }
}
