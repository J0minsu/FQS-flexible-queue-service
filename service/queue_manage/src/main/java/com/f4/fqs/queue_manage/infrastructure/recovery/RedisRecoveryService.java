package com.f4.fqs.queue_manage.infrastructure.recovery;

import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Redis 를 잃었을 때 대기열을 되살려요 (결정 로그: "Redis 복구는 Kafka 이벤트 재생이 주 경로").
 *
 * <h3>감지</h3>
 * 복구가 끝나면 Redis 에 표식 키 {@code fqs:redis-epoch} 를 남겨요. 이 키가 없으면 "Redis 가 비었다" 로 보고 복구해요.
 * 앱이 뜰 때와 주기적으로(기본 30초) 확인해서, queue_manage 가 켜져 있는 동안 Redis 가 재시작돼도 잡아내요.
 *
 * <h3>순서 (중요)</h3>
 * <ol>
 *   <li>잠금 {@code fqs:recovery-lock} (SET NX). queue_manage 가 여러 대여도 한 대만 복구해요.</li>
 *   <li>DB 에서 아직 끝나지 않은 큐 목록을 읽어요.</li>
 *   <li>Kafka 를 재생해서 대기열, 입장 기록, seq 를 먼저 써요.</li>
 *   <li><b>마지막에</b> meta 와 secret 을 DB 기준으로 등록해요. meta 가 없는 동안은 큐 서버가 요청을 거절해서
 *       (QUEUE_004, 게이트웨이 403), 복구 중에 새 대기자가 섞이거나 seq 가 겹치지 않아요. 이 시간이 곧 복구 중단 시간이에요.</li>
 *   <li>표식 키를 남기고 잠금을 풀어요.</li>
 * </ol>
 */
@Slf4j
@Service
public class RedisRecoveryService {

    static final String EPOCH_KEY = "fqs:redis-epoch";
    static final String LOCK_KEY = "fqs:recovery-lock";
    private static final EnumSet<QueueStatus> LIVE = EnumSet.of(
            QueueStatus.RESERVED, QueueStatus.PROVISIONING, QueueStatus.ACTIVE, QueueStatus.CLOSING);

    private final StringRedisTemplate redis;
    private final QueueRepository queueRepository;
    private final QueueRedisRegistry registry;
    private final QueueEventReplayer replayer;
    private final RedisQueueStateWriter writer;
    private final Clock clock;
    private final Duration admittedTtl;
    private final Duration lockTtl;
    private final MeterRegistry meters;

    public RedisRecoveryService(StringRedisTemplate redis, QueueRepository queueRepository, QueueRedisRegistry registry,
                                QueueEventReplayer replayer, RedisQueueStateWriter writer, Clock clock,
                                @Value("${fqs.queue.admitted-ttl:10m}") Duration admittedTtl,
                                @Value("${fqs.recovery.lock-ttl:10m}") Duration lockTtl,
                                ObjectProvider<MeterRegistry> meters) {
        this.redis = redis;
        this.queueRepository = queueRepository;
        this.registry = registry;
        this.replayer = replayer;
        this.writer = writer;
        this.clock = clock;
        this.admittedTtl = admittedTtl;
        this.lockTtl = lockTtl;
        this.meters = meters.getIfAvailable();
    }

    /** 표식 키가 없을 때만 복구해요. 앱 시작 직후와 주기적으로 불려요. */
    @Scheduled(initialDelayString = "${fqs.recovery.check-initial-delay:PT5S}",
            fixedDelayString = "${fqs.recovery.check-interval:PT30S}")
    public void recoverIfRedisWasLost() {
        try {
            if (Boolean.TRUE.equals(redis.hasKey(EPOCH_KEY))) {
                return;
            }
            log.warn("Redis epoch marker is missing. Redis may have been wiped. Starting recovery from Kafka.");
            recover();
        } catch (Exception e) {
            // 다음 주기에 다시 시도해요. 예외를 밖으로 던지면 스케줄러 로그만 지저분해져요.
            log.error("Redis recovery check failed: {}", e.toString(), e);
        }
    }

    /** 표식과 상관없이 복구해요. 다른 인스턴스가 복구 중이면 아무것도 하지 않고 null 을 돌려줘요. */
    public RecoveryReport recover() {
        String token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK_KEY, token, lockTtl))) {
            log.info("Another instance is recovering Redis. Skipping.");
            return null;
        }
        Instant started = clock.instant();
        try {
            List<Queue> queues = queueRepository.findByStatusIn(LIVE);
            QueueStateRebuilder rebuilder = new QueueStateRebuilder(
                    queues.stream().map(Queue::getId).toList(), admittedTtl, started);

            replayer.replay(rebuilder::apply);

            long waiting = 0;
            long admitted = 0;
            for (QueueStateRebuilder.QueueState state : rebuilder.result()) {
                writer.write(state);
                waiting += state.waiting.size();
                admitted += state.admitted.size();
            }
            // 문을 마지막에 열어요: meta/secret 이 생기는 순간부터 큐 서버가 요청을 받아요.
            for (Queue queue : queues) {
                registry.register(queue);
            }
            redis.opsForValue().set(EPOCH_KEY, started.toString());

            RecoveryReport report = new RecoveryReport(queues.size(), rebuilder.eventsRead(), waiting, admitted,
                    rebuilder.duplicatesSkipped(), rebuilder.addsWithoutSeq(), Duration.between(started, clock.instant()));
            log.warn("Redis recovery finished :: {}", report);
            record(report);
            return report;
        } finally {
            // 내가 잡은 잠금일 때만 풀어요. (복구가 lockTtl 보다 오래 걸리면 다른 인스턴스가 잡았을 수 있어요)
            if (token.equals(redis.opsForValue().get(LOCK_KEY))) {
                redis.delete(LOCK_KEY);
            }
        }
    }

    private void record(RecoveryReport report) {
        if (meters == null) return;
        meters.counter("fqs.redis.recovery.runs").increment();
        meters.timer("fqs.redis.recovery.duration").record(report.duration());
        meters.counter("fqs.redis.recovery.restored.waiting").increment(report.waitingRestored());
    }

    /**
     * @param queues           복구 대상 큐 수 (DB 에서 끝나지 않은 큐)
     * @param eventsRead       읽은 이벤트 수 (다른 큐 것 포함)
     * @param waitingRestored  대기열에 되돌린 사람 수
     * @param admittedRestored 아직 만료 전이라 되돌린 입장 기록 수
     * @param duplicates       같은 eventId 라 건너뛴 수
     * @param addsWithoutSeq   seq 가 없어 순서를 알 수 없어 건너뛴 진입 수 (스키마 이전 이벤트)
     * @param duration         걸린 시간 = 큐 서버가 요청을 거절한 시간의 대부분
     */
    public record RecoveryReport(int queues, long eventsRead, long waitingRestored, long admittedRestored,
                                 long duplicates, long addsWithoutSeq, Duration duration) {
    }
}
