package com.f4.fqs.queue.infrastructure.outbox;

import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.EventSourcingExecutor;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static com.f4.fqs.commons.domain.queue.QueueRedisKeys.outbox;
import static com.f4.fqs.commons.domain.queue.QueueRedisKeys.outboxLock;

/**
 * 입장 이벤트 아웃박스 → Kafka 전달.
 * <p>
 * consume.lua 가 대기열에서 꺼내는 것과 같은 스크립트 안에서 {@code queue:{id}:outbox} 스트림에 입장 이벤트를 남겨요.
 * 이 클래스는 그걸 Kafka 로 보내고, <b>브로커가 받았다고 확인된 항목만</b> 지워요. 그래서 Kafka 가 잠깐 죽어도
 * 입장 이벤트가 사라지지 않고, 살아나면 다시 보내져요. (Kafka 재생으로 Redis 를 복구할 때 이미 입장한 사람이
 * 대기열에 되살아나 두 번 입장하던 문제를 막아요.)
 * <ul>
 *   <li>빠른 길: 큐 서버가 consume 응답 직전에 {@link #drain(long)} 을 한 번 불러요. 평소에는 여기서 끝나요.</li>
 *   <li>느린 길: {@link #sweep()} 이 주기적으로 모든 큐의 아웃박스를 훑어서 남은 걸 다시 보내요 (Kafka 장애 뒤, 서버가 죽은 뒤).</li>
 *   <li>같은 큐를 동시에 비우지 않게 {@code queue:{id}:outbox-lock} 으로 짧게 잠가요. 잠겨 있으면 건너뛰어요 (다른 쪽이 보내는 중).</li>
 *   <li>보냈는데 지우기 전에 죽으면 같은 항목을 또 보내요 (at-least-once). eventId 를 "큐 + 스트림 항목 ID" 로 정해서
 *       몇 번을 보내도 eventId 가 같고, 복구 재생은 같은 eventId 를 한 번만 반영해요.</li>
 * </ul>
 */
@Slf4j
@Component
public class AdmissionOutboxRelay {

    public static final String PENDING_METRIC = "fqs.outbox.pending";

    private static final RedisScript<Long> UNLOCK = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0", Long.class);
    /** 빈 스트림 키를 치워요. 확인과 삭제가 한 스크립트라 그 사이에 새 항목이 들어와 사라지는 일이 없어요. */
    private static final RedisScript<Long> DELETE_IF_EMPTY = RedisScript.of(
            "if redis.call('EXISTS', KEYS[1]) == 1 and redis.call('XLEN', KEYS[1]) == 0 then return redis.call('DEL', KEYS[1]) end return 0", Long.class);

    private final ReactiveRedisTemplate<String, String> redis;
    private final EventSourcingExecutor executor;
    private final int batchSize;
    private final Duration lockTtl;
    private final AtomicLong pending = new AtomicLong();

    @Autowired
    public AdmissionOutboxRelay(ReactiveRedisTemplate<String, String> redis,
                                EventSourcingExecutor executor,
                                @Value("${fqs.outbox.batch-size:500}") int batchSize,
                                @Value("${fqs.outbox.lock-ttl:30s}") Duration lockTtl,
                                ObjectProvider<MeterRegistry> meterRegistry) {
        this(redis, executor, batchSize, lockTtl, meterRegistry.getIfAvailable());
    }

    public AdmissionOutboxRelay(ReactiveRedisTemplate<String, String> redis, EventSourcingExecutor executor,
                                int batchSize, Duration lockTtl, MeterRegistry meterRegistry) {
        this.redis = redis;
        this.executor = executor;
        this.batchSize = batchSize;
        this.lockTtl = lockTtl;
        if (meterRegistry != null) {
            Gauge.builder(PENDING_METRIC, pending, AtomicLong::get)
                    .description("아직 Kafka 로 못 보낸 입장 이벤트 수 (마지막 sweep 기준)")
                    .register(meterRegistry);
        }
    }

    /**
     * 큐 하나의 아웃박스를 비워요. 에러를 내지 않아요 (요청 처리 경로에서 불러도 안전).
     *
     * @return 이번에 보내고 지운 항목 수. 다른 곳이 잠그고 있으면 0
     */
    public Mono<Integer> drain(long queueId) {
        String token = UUID.randomUUID().toString();
        return redis.opsForValue().setIfAbsent(outboxLock(queueId), token, lockTtl)
                .flatMap(locked -> !Boolean.TRUE.equals(locked)
                        ? Mono.just(0)
                        : drainBatches(queueId, 0)
                            .flatMap(sent -> redis.execute(DELETE_IF_EMPTY, List.of(outbox(queueId))).then(Mono.just(sent)))
                            .flatMap(sent -> redis.execute(UNLOCK, List.of(outboxLock(queueId)), List.of(token)).then(Mono.just(sent))))
                .onErrorResume(e -> {
                    // 잠금은 TTL 로 풀려요. 남은 항목은 다음 sweep 이 다시 보내요.
                    log.warn("Outbox drain failed for queue {} :: {}", queueId, e.toString());
                    return Mono.just(0);
                });
    }

    /**
     * 모든 큐의 아웃박스를 훑어서 비우고, 남은 항목 수를 지표로 남겨요.
     * 큐 서버마다 돌지만 큐별 잠금 때문에 같은 큐를 동시에 보내지는 않아요.
     */
    @Scheduled(fixedDelayString = "${fqs.outbox.sweep-interval-ms:5000}", initialDelayString = "${fqs.outbox.sweep-interval-ms:5000}")
    public Mono<Long> sweep() {
        return redis.scan(ScanOptions.scanOptions().match(QueueRedisKeys.OUTBOX_SCAN_PATTERN).count(1000).build())
                .map(QueueRedisKeys::queueIdOfOutbox)
                .filter(queueId -> queueId >= 0)
                .distinct()
                .flatMap(queueId -> drain(queueId).then(redis.opsForStream().size(outbox(queueId))), 4)
                .reduce(0L, Long::sum)
                .doOnNext(left -> {
                    pending.set(left);
                    if (left > 0) {
                        log.warn("Outbox still has {} admission events not yet published to Kafka", left);
                    }
                })
                .onErrorResume(e -> {
                    log.warn("Outbox sweep failed :: {}", e.toString());
                    return Mono.empty();
                });
    }

    public long lastPendingCount() {
        return pending.get();
    }

    /** 같은 아웃박스 항목은 몇 번을 보내도 같은 eventId 예요. */
    public static UUID eventIdOf(long queueId, String recordId) {
        return UUID.nameUUIDFromBytes(("fqs-outbox:" + queueId + ":" + recordId).getBytes(StandardCharsets.UTF_8));
    }

    private Mono<Integer> drainBatches(long queueId, int sentSoFar) {
        String key = outbox(queueId);
        return redis.opsForStream().range(key, Range.unbounded(), Limit.limit().count(batchSize))
                .collectList()
                .flatMap(records -> {
                    if (records.isEmpty()) {
                        return Mono.just(sentSoFar);
                    }
                    return Flux.fromIterable(records)
                            .flatMap(record -> publish(queueId, record), 64)
                            .collectList()
                            .flatMap(done -> done.isEmpty()
                                    ? Mono.just(0)
                                    : redis.opsForStream().delete(key, done.toArray(RecordId[]::new)).thenReturn(done.size()))
                            .flatMap(done -> done == records.size() && records.size() == batchSize
                                    ? drainBatches(queueId, sentSoFar + done)
                                    : Mono.just(sentSoFar + done));
                });
    }

    /** 보냈으면 항목 ID, 못 보냈으면 비어 있어요 (그 항목은 남겨 두고 다음에 다시 보내요). */
    private Mono<RecordId> publish(long queueId, MapRecord<String, Object, Object> record) {
        QueueEvent event;
        try {
            event = toEvent(queueId, record);
        } catch (RuntimeException e) {
            // 형식이 깨진 항목은 몇 번을 해도 못 보내요. 남겨 두면 매번 다시 읽으니 로그를 남기고 지워요.
            log.error("Dropping malformed outbox entry {} of queue {} :: {} / cause: {}", record.getId(), queueId, record.getValue(), e.toString());
            return Mono.just(record.getId());
        }
        return executor.publishQueueEvent(event)
                .thenReturn(record.getId())
                .onErrorResume(e -> Mono.empty());
    }

    static QueueEvent toEvent(long queueId, MapRecord<String, Object, Object> record) {
        Map<Object, Object> fields = record.getValue();
        String type = String.valueOf(fields.get("type"));
        if (!"CONSUME_QUEUE".equals(type)) {
            throw new IllegalArgumentException("unknown outbox event type: " + type);
        }
        UUID userId = UUID.fromString(String.valueOf(fields.get("userId")));
        Object tenant = fields.get("tenantId");
        Long tenantId = tenant == null || tenant.toString().isEmpty() ? null : Long.valueOf(tenant.toString());
        Instant occurredAt = Instant.ofEpochMilli(Long.parseLong(String.valueOf(fields.get("at"))));
        return QueueEvent.consumeQueue(tenantId, queueId, userId, eventIdOf(queueId, record.getId().getValue()), occurredAt);
    }
}
