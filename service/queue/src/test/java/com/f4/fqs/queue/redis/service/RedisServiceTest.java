package com.f4.fqs.queue.redis.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.ReactiveRedisConnection;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 Redis 로 Lua 스크립트를 검증해요. localhost:6379(REDIS_HOST/REDIS_PORT 로 변경 가능)에 Redis 가 없으면 건너뛰어요.
 * 테스트용 DB 15 번을 쓰고, 테스트마다 비워요.
 */
class RedisServiceTest {

    private static LettuceConnectionFactory factory;
    private static ReactiveStringRedisTemplate redis;
    private static RedisService serverA;
    private static RedisService serverB;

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
        // 같은 Redis 를 보는 큐 서버 두 대
        serverA = new RedisService(redis, Duration.ofMinutes(10));
        serverB = new RedisService(redis, Duration.ofMinutes(10));
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void flush() {
        redis.execute(c -> c.serverCommands().flushDb()).blockLast();
    }

    private static void openQueue(long queueId, String status, long maxWaiting) {
        redis.opsForHash().putAll(QueueRedisKeys.meta(queueId), Map.of(
                QueueRedisKeys.FIELD_STATUS, status,
                QueueRedisKeys.FIELD_MAX_WAITING, String.valueOf(maxWaiting),
                QueueRedisKeys.FIELD_TENANT_ID, "1")).block();
    }

    @Test
    void 진입하면_1부터_순번이_매겨지고_순번조회는_0부터다() {
        openQueue(1, "ACTIVE", 0);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        assertThat(serverA.lineUp(1, first).block()).isEqualTo(1L);
        assertThat(serverA.lineUp(1, second).block()).isEqualTo(2L);

        assertThat(serverA.getMyRank(1, first.toString()).block()).isEqualTo(0L);
        assertThat(serverA.getMyRank(1, second.toString()).block()).isEqualTo(1L);
    }

    @Test
    void 없는_큐에는_진입할_수_없다() {
        assertThatThrownBy(() -> serverA.lineUp(404, UUID.randomUUID()).block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.QUEUE_NOT_FOUND);
    }

    @Test
    void ACTIVE가_아니면_진입할_수_없지만_CLOSING이면_남은_대기자는_입장시킨다() {
        openQueue(1, "ACTIVE", 0);
        UUID waiting = UUID.randomUUID();
        serverA.lineUp(1, waiting).block();
        openQueue(1, "CLOSING", 0);

        assertThatThrownBy(() -> serverA.lineUp(1, UUID.randomUUID()).block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.QUEUE_NOT_ACCEPTING);
        assertThat(serverA.consume(1L, 1, 10).block()).containsExactly(waiting.toString());
    }

    @Test
    void 끝난_큐는_입장시킬_수_없다() {
        openQueue(1, "ENDED", 0);

        assertThatThrownBy(() -> serverA.consume(1L, 1, 1).block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.QUEUE_NOT_CONSUMABLE);
    }

    @Test
    void 동시_대기자_상한을_넘으면_거절한다() {
        openQueue(1, "ACTIVE", 2);
        serverA.lineUp(1, UUID.randomUUID()).block();
        serverA.lineUp(1, UUID.randomUUID()).block();

        assertThatThrownBy(() -> serverA.lineUp(1, UUID.randomUUID()).block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.QUEUE_FULL);
    }

    @Test
    void 입장한_사용자는_순번조회에서_이미_입장함으로_나온다() {
        openQueue(1, "ACTIVE", 0);
        UUID user = UUID.randomUUID();
        serverA.lineUp(1, user).block();

        assertThat(serverA.consume(1L, 1, 1).block()).containsExactly(user.toString());

        assertThatThrownBy(() -> serverA.getMyRank(1, user.toString()).block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.ALREADY_ADMITTED);
        assertThatThrownBy(() -> serverA.getMyRank(1, UUID.randomUUID().toString()).block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.NOT_EXIST_WAITING_INFO);
    }

    @Test
    void 입장시키면_같은_스크립트에서_아웃박스에_입장_이벤트가_남는다() {
        openQueue(1, "ACTIVE", 0);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        serverA.lineUp(1, first).block();
        serverA.lineUp(1, second).block();

        serverA.consume(7L, 1, 2).block();

        List<MapRecord<String, Object, Object>> entries =
                redis.opsForStream().range(QueueRedisKeys.outbox(1), Range.unbounded()).collectList().block();
        assertThat(entries).hasSize(2);
        assertThat(entries).extracting(e -> e.getValue().get("userId"))
                .containsExactly(first.toString(), second.toString());
        assertThat(entries).allSatisfy(e -> {
            assertThat(e.getValue().get("type")).isEqualTo("CONSUME_QUEUE");
            assertThat(e.getValue().get("tenantId")).isEqualTo("7");
            assertThat(Long.parseLong((String) e.getValue().get("at"))).isPositive();
        });
    }

    @Test
    void 빈_큐에서_입장시키면_빈_목록이다() {
        openQueue(1, "ACTIVE", 0);

        assertThat(serverA.consume(1L, 1, 5).block()).isEmpty();
    }

    @Test
    void 큐끼리_키가_섞이지_않는다() {
        openQueue(1, "ACTIVE", 0);
        openQueue(2, "ACTIVE", 0);
        UUID inOne = UUID.randomUUID();
        serverA.lineUp(1, inOne).block();

        assertThat(serverA.consume(1L, 2, 10).block()).isEmpty();
        assertThat(serverA.consume(1L, 1, 10).block()).containsExactly(inOne.toString());
    }

    @Test
    void 서버_2대가_큐_20개를_동시에_처리해도_중복_없이_순서대로_나온다() {
        int queues = 20;
        int perQueue = 50;
        List<List<UUID>> expected = new ArrayList<>();
        for (int q = 1; q <= queues; q++) {
            openQueue(q, "ACTIVE", 0);
            List<UUID> users = new ArrayList<>();
            for (int i = 0; i < perQueue; i++) {
                UUID user = UUID.randomUUID();
                // 진입도 두 서버가 번갈아 받아요
                (i % 2 == 0 ? serverA : serverB).lineUp(q, user).block();
                users.add(user);
            }
            expected.add(users);
        }

        for (int q = 1; q <= queues; q++) {
            long queueId = q;
            // 두 서버가 같은 큐에 consume(3) 을 동시에 여러 번 보내요
            List<List<String>> batches = Flux.fromStream(IntStream.range(0, 40).boxed())
                    .flatMap(i -> Mono.defer(() -> (i % 2 == 0 ? serverA : serverB).consume(1L, queueId, 3))
                            .subscribeOn(Schedulers.parallel()))
                    .collectList()
                    .block(Duration.ofSeconds(30));

            List<String> all = batches.stream().flatMap(List::stream).toList();
            Set<String> unique = new HashSet<>(all);
            assertThat(all).hasSize(perQueue);
            assertThat(unique).hasSize(perQueue);
            // 꺼낸 사람 수와 아웃박스에 남은 입장 이벤트 수가 정확히 같아요 (동시 요청에서도 빠지거나 겹치지 않음)
            assertThat(redis.opsForStream().size(QueueRedisKeys.outbox(queueId)).block()).isEqualTo((long) perQueue);

            // 각 배치 안에서는 진입 순서가 유지돼요
            List<String> order = expected.get(q - 1).stream().map(UUID::toString).toList();
            for (List<String> batch : batches) {
                for (int i = 1; i < batch.size(); i++) {
                    assertThat(order.indexOf(batch.get(i))).isGreaterThan(order.indexOf(batch.get(i - 1)));
                }
            }
        }
    }
}
