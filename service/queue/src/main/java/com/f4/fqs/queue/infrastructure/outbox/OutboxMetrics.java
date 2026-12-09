package com.f4.fqs.queue.infrastructure.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.time.Clock;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 입장 이벤트 아웃박스 지표. "Kafka 로 못 보낸 게 얼마나, 얼마나 오래 쌓여 있나"와 "릴레이가 살아 있나"를 봐요.
 * <p>
 * 이름은 Prometheus 에서 점이 밑줄로 바뀌어요 (예: {@code fqs.outbox.oldest.age} → {@code fqs_outbox_oldest_age_seconds}).
 * <table>
 *   <tr><th>지표</th><th>뜻</th><th>알림 예</th></tr>
 *   <tr><td>{@code fqs.outbox.pending}</td><td>마지막 sweep 뒤에도 남은 항목 수 (모든 큐 합)</td><td>-</td></tr>
 *   <tr><td>{@code fqs.outbox.oldest.age}</td><td>가장 오래 못 보낸 항목의 나이(초). 0 이면 밀린 게 없음</td><td>60초 넘게 유지되면 Kafka 장애</td></tr>
 *   <tr><td>{@code fqs.outbox.dropped}</td><td>형식이 깨져 버린 항목 수. 복구 때 빠지는 이벤트라 0 이어야 정상</td><td>증가하면 바로</td></tr>
 *   <tr><td>{@code fqs.outbox.errors{stage}}</td><td>릴레이 자체(Redis 호출)가 실패한 횟수. Kafka 실패는 {@code fqs.events.publish} 에 있어요</td><td>계속 오르면</td></tr>
 *   <tr><td>{@code fqs.outbox.sweep}</td><td>sweep 한 번에 걸린 시간 (Timer). count 가 안 오르면 sweep 이 멈춘 거예요</td><td>5분간 0회</td></tr>
 * </table>
 */
public class OutboxMetrics {

    public static final String PENDING = "fqs.outbox.pending";
    public static final String OLDEST_AGE = "fqs.outbox.oldest.age";
    public static final String DROPPED = "fqs.outbox.dropped";
    public static final String ERRORS = "fqs.outbox.errors";
    public static final String SWEEP = "fqs.outbox.sweep";

    private final MeterRegistry registry;
    private final Clock clock;
    private final AtomicLong pending = new AtomicLong();
    /** 가장 오래된 미발송 항목의 생성 시각(epoch ms). 없으면 0. */
    private final AtomicLong oldestEntryMillis = new AtomicLong();
    private final Counter dropped;
    private final Counter drainErrors;
    private final Counter sweepErrors;
    private final Timer sweepTimer;

    public OutboxMetrics(MeterRegistry registry) {
        this(registry, Clock.systemUTC());
    }

    public OutboxMetrics(MeterRegistry registry, Clock clock) {
        this.registry = registry == null ? new SimpleMeterRegistry() : registry;
        this.clock = clock;
        Gauge.builder(PENDING, pending, AtomicLong::get)
                .description("아직 Kafka 로 못 보낸 입장 이벤트 수 (마지막 sweep 기준)")
                .register(this.registry);
        TimeGauge.builder(OLDEST_AGE, this, TimeUnit.MILLISECONDS, OutboxMetrics::oldestAgeMillis)
                .description("가장 오래 Kafka 로 못 보낸 입장 이벤트의 나이 (마지막 sweep 기준, 지금 시각으로 계산)")
                .register(this.registry);
        this.dropped = Counter.builder(DROPPED)
                .description("형식이 깨져서 보내지 않고 버린 아웃박스 항목 수")
                .register(this.registry);
        this.drainErrors = errorCounter("drain");
        this.sweepErrors = errorCounter("sweep");
        this.sweepTimer = Timer.builder(SWEEP)
                .description("아웃박스 sweep 한 번에 걸린 시간")
                .register(this.registry);
    }

    private Counter errorCounter(String stage) {
        return Counter.builder(ERRORS)
                .description("아웃박스 릴레이의 Redis 작업 실패 횟수")
                .tag("stage", stage)
                .register(registry);
    }

    /** sweep 결과를 반영해요. @param oldestMillis 남은 항목 중 가장 오래된 것의 생성 시각, 없으면 0 */
    void backlog(long pendingCount, long oldestMillis) {
        pending.set(pendingCount);
        oldestEntryMillis.set(pendingCount == 0 ? 0 : oldestMillis);
    }

    void dropped() {
        dropped.increment();
    }

    void drainFailed() {
        drainErrors.increment();
    }

    void sweepFailed() {
        sweepErrors.increment();
    }

    Timer.Sample startSweep() {
        return Timer.start(registry);
    }

    void sweepFinished(Timer.Sample sample) {
        sample.stop(sweepTimer);
    }

    public long pending() {
        return pending.get();
    }

    /**
     * 지금 기준 나이라서 sweep 사이에도 계속 자라요. 그래서 sweep 이 멈춰도 알림이 울려요
     * (값을 sweep 때만 계산하면 마지막 값에 멈춰 있어서 "괜찮아 보이는" 문제가 생겨요).
     */
    double oldestAgeMillis() {
        long oldest = oldestEntryMillis.get();
        return oldest == 0 ? 0 : Math.max(0, clock.millis() - oldest);
    }
}
