package com.f4.fqs.queue.infrastructure.outbox;

import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.kafka.message.EventType;
import com.f4.fqs.commons.kafka.message.QueueEvent;
import com.f4.fqs.commons.kafka.publish.EventPublishMetrics;
import com.f4.fqs.commons.kafka.publish.ReactiveQueueEventPublisher;
import com.f4.fqs.commons.kafka.publish.EventSender;
import com.f4.fqs.commons.kafka.publish.QueueEventPublisher;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import com.f4.fqs.queue.application.service.QueueService;
import com.f4.fqs.queue.redis.service.RedisService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.ReactiveRedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 Redis + 가짜 Kafka 프로듀서로 아웃박스를 검증해요. localhost:6379 에 Redis 가 없으면 건너뛰어요. 테스트용 DB 14 번.
 * <p>
 * 핵심 시나리오: Kafka 가 죽어 있는 동안 입장시켜도, 그 입장 이벤트가 사라지지 않고 Kafka 가 살아나면 나간다.
 * (예전에는 여기서 이벤트가 영영 빠져서, 나중에 Redis 를 Kafka 재생으로 복구하면 이미 입장한 사람이 대기열에 되살아났어요.)
 */
class AdmissionOutboxRelayTest {

    private static final long QUEUE = 42L;
    private static final long TENANT = 7L;

    private static LettuceConnectionFactory factory;
    private static ReactiveStringRedisTemplate redis;

    /** 브로커가 실제로 받은 이벤트 */
    private final List<QueueEvent> delivered = new CopyOnWriteArrayList<>();
    private final AtomicBoolean kafkaUp = new AtomicBoolean(true);
    /** 브로커는 받았지만 ack 가 유실되는 상황 (보낸 쪽은 실패로 봄) */
    private final AtomicBoolean ackLost = new AtomicBoolean(false);
    private final Set<UUID> failingUsers = ConcurrentHashMap.newKeySet();

    private EventPublishMetrics metrics;
    private SimpleMeterRegistry meterRegistry;
    private RedisService redisService;
    private AdmissionOutboxRelay relay;
    private QueueService queueService;

    private ReactiveQueueEventPublisher publisher(EventSender sender) {
        return new ReactiveQueueEventPublisher(new QueueEventPublisher(sender, metrics), Duration.ofSeconds(1));
    }

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(
                System.getenv().getOrDefault("REDIS_HOST", "localhost"),
                Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
        factory.setDatabase(14);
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
    }

    @AfterAll
    static void disconnect() {
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void setUp() {
        redis.execute(c -> c.serverCommands().flushDb()).blockLast();
        EventSender sender = (topic, key, message) -> {
            if (!kafkaUp.get() || failingUsers.contains(message.userId())) {
                return CompletableFuture.failedFuture(new IllegalStateException("broker unavailable"));
            }
            delivered.add(message);
            return ackLost.get()
                    ? CompletableFuture.failedFuture(new IllegalStateException("ack timeout"))
                    : CompletableFuture.completedFuture(null);
        };
        metrics = new EventPublishMetrics(null);
        ReactiveQueueEventPublisher executor = publisher(sender);
        meterRegistry = new SimpleMeterRegistry();
        redisService = new RedisService(redis, Duration.ofMinutes(10));
        relay = new AdmissionOutboxRelay(redis, executor, 500, Duration.ofSeconds(30), meterRegistry);
        queueService = new QueueService(redisService, executor, relay, 1000);

        redis.opsForHash().putAll(QueueRedisKeys.meta(QUEUE), Map.of(
                QueueRedisKeys.FIELD_STATUS, "ACTIVE",
                QueueRedisKeys.FIELD_MAX_WAITING, "0",
                QueueRedisKeys.FIELD_TENANT_ID, String.valueOf(TENANT))).block();
    }

    private List<UUID> lineUp(int count) {
        List<UUID> users = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID user = UUID.randomUUID();
            redisService.lineUp(QUEUE, user).block();
            users.add(user);
        }
        return users;
    }

    private long outboxSize() {
        return redis.opsForStream().size(QueueRedisKeys.outbox(QUEUE)).block();
    }

    private List<UUID> deliveredConsumes() {
        return delivered.stream().filter(e -> e.eventType() == EventType.CONSUME_QUEUE).map(QueueEvent::userId).toList();
    }

    @Test
    void 평소에는_입장_응답_전에_이벤트가_나가고_아웃박스는_비워진다() {
        List<UUID> users = lineUp(3);

        List<String> admitted = queueService.consume(TENANT, QUEUE, 3).block();

        assertThat(admitted).containsExactlyElementsOf(users.stream().map(UUID::toString).toList());
        assertThat(deliveredConsumes()).containsExactlyInAnyOrderElementsOf(users);
        assertThat(delivered).allSatisfy(e -> {
            assertThat(e.tenantId()).isEqualTo(TENANT);
            assertThat(e.queueId()).isEqualTo(QUEUE);
            assertThat(e.eventId()).isNotNull();
            assertThat(e.occurredAt()).isNotNull();
        });
        assertThat(delivered).extracting(QueueEvent::eventId).doesNotHaveDuplicates();
        assertThat(redis.hasKey(QueueRedisKeys.outbox(QUEUE)).block()).isFalse();
    }

    @Test
    void Kafka가_죽어_있어도_입장은_성공하고_이벤트는_아웃박스에_남았다가_살아나면_나간다() {
        List<UUID> users = lineUp(3);
        kafkaUp.set(false);

        List<String> admitted = queueService.consume(TENANT, QUEUE, 3).block();

        assertThat(admitted).hasSize(3);
        assertThat(deliveredConsumes()).isEmpty();
        assertThat(outboxSize()).isEqualTo(3);
        assertThat(metrics.failureCount()).isEqualTo(3.0);
        assertThat(relay.sweep().block()).isEqualTo(3L);
        assertThat(meterRegistry.get(AdmissionOutboxRelay.PENDING_METRIC).gauge().value()).isEqualTo(3.0);

        kafkaUp.set(true);
        assertThat(relay.sweep().block()).isZero();

        assertThat(deliveredConsumes()).containsExactlyInAnyOrderElementsOf(users);
        assertThat(redis.hasKey(QueueRedisKeys.outbox(QUEUE)).block()).isFalse();
        assertThat(meterRegistry.get(AdmissionOutboxRelay.PENDING_METRIC).gauge().value()).isZero();
        // sweep 이 돌 때마다 Timer 가 올라요. 이게 멈추면 릴레이가 멈춘 거예요.
        assertThat(meterRegistry.get(OutboxMetrics.SWEEP).timer().count()).isEqualTo(2);
    }

    @Test
    void 못_보낸_항목이_있으면_가장_오래된_항목의_나이를_지표로_남기고_비면_0으로_돌아온다() {
        kafkaUp.set(false);
        // 스트림 항목 ID 의 앞부분이 생성 시각(ms)이에요. 아주 오래된 항목을 직접 넣어요.
        redis.opsForStream().add(StreamRecords.newRecord()
                .in(QueueRedisKeys.outbox(QUEUE))
                .withId(RecordId.of("1000-0"))
                .ofMap(Map.of("type", "CONSUME_QUEUE", "userId", UUID.randomUUID().toString(),
                        "tenantId", String.valueOf(TENANT), "at", "1000"))).block();

        relay.sweep().block();

        double ageSeconds = meterRegistry.get(OutboxMetrics.OLDEST_AGE).timeGauge().value(TimeUnit.SECONDS);
        assertThat(ageSeconds).isGreaterThan(Duration.ofDays(365).toSeconds());

        kafkaUp.set(true);
        relay.sweep().block();
        assertThat(meterRegistry.get(OutboxMetrics.OLDEST_AGE).timeGauge().value(TimeUnit.SECONDS)).isZero();
    }

    @Test
    void 일부만_실패하면_실패한_것만_남는다() {
        List<UUID> users = lineUp(3);
        failingUsers.add(users.get(1));

        queueService.consume(TENANT, QUEUE, 3).block();

        assertThat(deliveredConsumes()).containsExactlyInAnyOrder(users.get(0), users.get(2));
        assertThat(outboxSize()).isEqualTo(1);

        failingUsers.clear();
        relay.drain(QUEUE).block();

        assertThat(deliveredConsumes()).containsExactlyInAnyOrderElementsOf(users);
        assertThat(deliveredConsumes()).doesNotHaveDuplicates();
    }

    @Test
    void ack가_유실돼_다시_보내도_eventId가_같아서_재생에서_한_번만_반영된다() {
        lineUp(1);
        ackLost.set(true);

        queueService.consume(TENANT, QUEUE, 1).block();
        assertThat(outboxSize()).isEqualTo(1);

        ackLost.set(false);
        relay.drain(QUEUE).block();

        assertThat(delivered).hasSize(2);
        assertThat(delivered.get(0).eventId()).isEqualTo(delivered.get(1).eventId());
        assertThat(delivered.get(0).occurredAt()).isEqualTo(delivered.get(1).occurredAt());
        assertThat(redis.hasKey(QueueRedisKeys.outbox(QUEUE)).block()).isFalse();
    }

    @Test
    void 다른_곳이_비우는_중이면_건너뛰고_항목은_남겨_둔다() {
        lineUp(2);
        redis.opsForValue().set(QueueRedisKeys.outboxLock(QUEUE), "other-server", Duration.ofSeconds(30)).block();

        assertThat(queueService.consume(TENANT, QUEUE, 2).block()).hasSize(2);

        assertThat(delivered).isEmpty();
        assertThat(outboxSize()).isEqualTo(2);
        // 남의 잠금은 풀지 않아요
        assertThat(redis.opsForValue().get(QueueRedisKeys.outboxLock(QUEUE)).block()).isEqualTo("other-server");

        redis.delete(QueueRedisKeys.outboxLock(QUEUE)).block();
        relay.sweep().block();
        assertThat(deliveredConsumes()).hasSize(2);
    }

    @Test
    void 한_번에_읽는_양보다_많이_쌓여도_끝까지_비운다() {
        relay = new AdmissionOutboxRelay(redis, publisher((t, k, m) -> {
            delivered.add(m);
            return CompletableFuture.completedFuture(null);
        }), 2, Duration.ofSeconds(30), (io.micrometer.core.instrument.MeterRegistry) null);
        lineUp(5);
        redisService.consume(TENANT, QUEUE, 5).block();

        assertThat(relay.drain(QUEUE).block()).isEqualTo(5);
        assertThat(deliveredConsumes()).hasSize(5);
    }

    @Test
    void 형식이_깨진_항목은_로그를_남기고_버린다() {
        redis.opsForStream().add(QueueRedisKeys.outbox(QUEUE), Map.of("type", "CONSUME_QUEUE", "userId", "not-a-uuid", "at", "1")).block();

        assertThat(relay.drain(QUEUE).block()).isEqualTo(1);
        assertThat(delivered).isEmpty();
        assertThat(redis.hasKey(QueueRedisKeys.outbox(QUEUE)).block()).isFalse();
        // 버린 항목은 복구 때 빠지는 이벤트라 지표로 꼭 보여요.
        assertThat(meterRegistry.get(OutboxMetrics.DROPPED).counter().count()).isEqualTo(1.0);
    }

    @Test
    void 같은_항목의_eventId는_항상_같고_항목이_다르면_다르다() {
        assertThat(AdmissionOutboxRelay.eventIdOf(1, "1-0")).isEqualTo(AdmissionOutboxRelay.eventIdOf(1, "1-0"));
        assertThat(AdmissionOutboxRelay.eventIdOf(1, "1-0")).isNotEqualTo(AdmissionOutboxRelay.eventIdOf(1, "1-1"));
        assertThat(AdmissionOutboxRelay.eventIdOf(1, "1-0")).isNotEqualTo(AdmissionOutboxRelay.eventIdOf(2, "1-0"));
    }
}
