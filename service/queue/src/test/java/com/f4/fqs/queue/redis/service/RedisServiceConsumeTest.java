package com.f4.fqs.queue.redis.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.f4.fqs.commons.domain.util.CommonConstraints.QUEUE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 Redis 가 필요한 테스트. 로컬 Redis(기본 localhost:6379, REDIS_HOST/REDIS_PORT 로 변경 가능)가
 * 없으면 건너뛴다. 테스트용 DB 15 번을 사용한다.
 */
class RedisServiceConsumeTest {

    private static LettuceConnectionFactory factory;
    private static ReactiveStringRedisTemplate redis;
    private static RedisService redisService;

    @BeforeAll
    static void setUp() {
        factory = new LettuceConnectionFactory(
                System.getenv().getOrDefault("REDIS_HOST", "localhost"),
                Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
        factory.setDatabase(15);
        factory.afterPropertiesSet();
        boolean available;
        try {
            available = "PONG".equals(((org.springframework.data.redis.connection.ReactiveRedisConnection) factory.getReactiveConnection()).ping().block(Duration.ofSeconds(2)));
        } catch (Exception e) {
            available = false;
        }
        assumeTrue(available, "Redis is not available");
        redis = new ReactiveStringRedisTemplate(factory);
        redisService = new RedisService(redis);
    }

    @AfterAll
    static void tearDown() {
        if (redis != null) redis.delete(QUEUE_NAME).block();
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void clean() {
        redis.delete(QUEUE_NAME).block();
    }

    @Test
    void 먼저_들어온_순서대로_꺼내고_꺼낸_사용자는_대기열에서_사라진다() {
        List<UUID> users = IntStream.range(0, 5).mapToObj(i -> UUID.randomUUID()).toList();
        for (int i = 0; i < users.size(); i++) {
            redis.opsForZSet().add(QUEUE_NAME, users.get(i).toString(), i).block();
        }

        List<String> first = redisService.consume(2).block();
        List<String> rest = redisService.consume(10).block();

        assertThat(first).containsExactly(users.get(0).toString(), users.get(1).toString());
        assertThat(rest).containsExactly(users.get(2).toString(), users.get(3).toString(), users.get(4).toString());
        assertThat(redis.opsForZSet().size(QUEUE_NAME).block()).isZero();
    }

    @Test
    void 대기열에_있는_사용자의_순번은_0부터_센다() {
        redis.opsForZSet().add(QUEUE_NAME, "first", 1).block();
        redis.opsForZSet().add(QUEUE_NAME, "second", 2).block();

        assertThat(redisService.getMyRank("second").block()).isEqualTo(1L);
    }

    @Test
    void 대기열에_없는_사용자의_순번_조회는_QUEUE_001_에러() {
        redis.opsForZSet().add(QUEUE_NAME, "someone", 1).block();

        assertThatThrownBy(() -> redisService.getMyRank("not-in-queue").block())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(QueueErrorCode.NOT_EXIST_WAITING_INFO);
    }

    @Test
    void 빈_대기열을_consume하면_빈_리스트() {
        assertThat(redisService.consume(3).block()).isEmpty();
    }

    @Test
    void 동시에_consume해도_같은_사용자가_두번_나오지_않는다() {
        int total = 2_000;
        Flux.range(0, total)
                .flatMap(i -> redis.opsForZSet().add(QUEUE_NAME, "user-" + i, i))
                .blockLast();

        // 200 개의 consume 요청을 동시에 실행 (요청당 최대 15명) -> 총 요청량(3000) > 대기 인원(2000)
        List<List<String>> results = Flux.range(0, 200)
                .flatMap(i -> Mono.defer(() -> redisService.consume(15)).subscribeOn(Schedulers.parallel()), 64)
                .collectList()
                .block(Duration.ofSeconds(30));

        List<String> all = results.stream().flatMap(List::stream).toList();
        Set<String> unique = new HashSet<>(all);

        assertThat(all).hasSize(total);          // 아무도 유실되지 않고
        assertThat(unique).hasSize(all.size());  // 중복도 없다
        assertThat(redis.opsForZSet().size(QUEUE_NAME).block()).isZero();
    }
}
