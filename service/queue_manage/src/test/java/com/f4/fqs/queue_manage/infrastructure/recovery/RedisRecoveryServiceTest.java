package com.f4.fqs.queue_manage.infrastructure.recovery;

import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.commons.kafka_common.message.EventType;
import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Redis 를 비운 뒤 복구했을 때 대기 순서, 입장 기록, seq, meta/secret 이 돌아오는지 실제 Redis(DB 15)로 확인해요.
 * Kafka 는 가짜 재생기로 바꿔요 (Kafka 읽기는 QueueEventReplayerTest 가 따로 확인).
 */
class RedisRecoveryServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-20T12:00:00Z");

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    private QueueRepository queues;
    private List<QueueEvent> events;
    private RedisRecoveryService service;

    @BeforeAll
    static void connect() {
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
    }

    @AfterAll
    static void close() {
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void setUp() {
        redis.execute(c -> {
            c.serverCommands().flushDb();
            return null;
        }, true);
        queues = mock(QueueRepository.class);
        QueueEventReplayer replayer = new QueueEventReplayer("unused:9092", Duration.ofSeconds(1)) {
            @Override
            public void replay(Consumer<QueueEvent> sink) {
                events.forEach(sink);
            }
        };
        @SuppressWarnings("unchecked")
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> noMeters = mock(ObjectProvider.class);
        service = new RedisRecoveryService(redis, queues, new QueueRedisRegistry(redis), replayer,
                new RedisQueueStateWriter(redis), Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(10), Duration.ofMinutes(1), noMeters);
    }

    private static Queue activeQueue(long id, String hash) {
        Queue q = Queue.createShared(7L, 7L, "q", hash, 7_500);
        ReflectionTestUtils.setField(q, "id", id);
        return q;
    }

    @Test
    void 비어_버린_Redis를_이벤트로_되살리고_새_진입은_뒤에_선다() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        when(queues.findByStatusIn(any())).thenReturn(List.of(activeQueue(42L, "hash-42")));
        events = List.of(
                new QueueEvent(1, UUID.randomUUID(), 7L, 42L, EventType.ADD_QUEUE, a, 1L, NOW.minusSeconds(300)),
                new QueueEvent(1, UUID.randomUUID(), 7L, 42L, EventType.ADD_QUEUE, b, 2L, NOW.minusSeconds(200)),
                new QueueEvent(1, UUID.randomUUID(), 7L, 42L, EventType.ADD_QUEUE, c, 3L, NOW.minusSeconds(100)),
                new QueueEvent(1, UUID.randomUUID(), 7L, 42L, EventType.CONSUME_QUEUE, a, null, NOW.minusSeconds(60)));

        service.recoverIfRedisWasLost();

        assertThat(redis.opsForZSet().range(QueueRedisKeys.waiting(42L), 0, -1)).containsExactly(b.toString(), c.toString());
        assertThat(redis.opsForZSet().score(QueueRedisKeys.admitted(42L), a.toString()))
                .isEqualTo((double) NOW.minusSeconds(60).plus(Duration.ofMinutes(10)).toEpochMilli());
        assertThat(redis.opsForValue().get(QueueRedisKeys.seq(42L))).isEqualTo("3");
        assertThat(redis.opsForHash().get(QueueRedisKeys.meta(42L), QueueRedisKeys.FIELD_STATUS)).isEqualTo("ACTIVE");
        assertThat(redis.hasKey("secret:hash-42")).isTrue();
        assertThat(redis.hasKey(RedisRecoveryService.EPOCH_KEY)).isTrue();
        assertThat(redis.hasKey(RedisRecoveryService.LOCK_KEY)).isFalse();
        // 복구 뒤 새로 들어오는 사람은 INCR 로 4번을 받아서 복구된 사람 뒤에 서요.
        assertThat(redis.opsForValue().increment(QueueRedisKeys.seq(42L))).isEqualTo(4L);
    }

    @Test
    void 표식이_있으면_복구하지_않는다() {
        redis.opsForValue().set(RedisRecoveryService.EPOCH_KEY, "x");
        when(queues.findByStatusIn(any())).thenThrow(new AssertionError("should not run"));

        service.recoverIfRedisWasLost();

        assertThat(redis.hasKey(QueueRedisKeys.meta(42L))).isFalse();
    }

    @Test
    void 다른_인스턴스가_복구_중이면_건너뛴다() {
        redis.opsForValue().set(RedisRecoveryService.LOCK_KEY, "someone-else");

        assertThat(service.recover()).isNull();
        assertThat(redis.opsForValue().get(RedisRecoveryService.LOCK_KEY)).isEqualTo("someone-else");
    }

    @Test
    void 일부가_남아_있는_Redis에서도_기존_값을_망가뜨리지_않는다() {
        UUID a = UUID.randomUUID(), late = UUID.randomUUID();
        when(queues.findByStatusIn(any())).thenReturn(List.of(activeQueue(42L, "hash-42")));
        // Redis 에는 이벤트보다 앞선 상태(seq 10, 이벤트에 없는 대기자)가 남아 있다고 가정
        redis.opsForValue().set(QueueRedisKeys.seq(42L), "10");
        redis.opsForZSet().add(QueueRedisKeys.waiting(42L), late.toString(), 10);
        events = List.of(new QueueEvent(1, UUID.randomUUID(), 7L, 42L, EventType.ADD_QUEUE, a, 1L, NOW));

        service.recover();

        assertThat(redis.opsForValue().get(QueueRedisKeys.seq(42L))).isEqualTo("10");
        assertThat(redis.opsForZSet().range(QueueRedisKeys.waiting(42L), 0, -1)).containsExactly(a.toString(), late.toString());
        assertThat(QueueStatus.ACTIVE.name()).isEqualTo(redis.opsForHash().get(QueueRedisKeys.meta(42L), QueueRedisKeys.FIELD_STATUS));
    }
}
