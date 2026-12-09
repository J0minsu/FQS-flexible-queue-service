package com.f4.fqs.queue.infrastructure.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void 가장_오래된_항목의_나이는_sweep_사이에도_지금_시각_기준으로_자란다() {
        MutableClock clock = new MutableClock(10_000);
        OutboxMetrics metrics = new OutboxMetrics(registry, clock);

        metrics.backlog(3, 4_000);
        assertThat(age()).isEqualTo(6.0);

        clock.now = 70_000; // sweep 이 멈춰도 값이 멈추지 않아야 알림이 울려요
        assertThat(age()).isEqualTo(66.0);

        metrics.backlog(0, 0);
        assertThat(age()).isZero();
        assertThat(registry.get(OutboxMetrics.PENDING).gauge().value()).isZero();
    }

    @Test
    void 릴레이_오류는_단계별로_센다() {
        OutboxMetrics metrics = new OutboxMetrics(registry);

        metrics.drainFailed();
        metrics.drainFailed();
        metrics.sweepFailed();

        assertThat(registry.get(OutboxMetrics.ERRORS).tag("stage", "drain").counter().count()).isEqualTo(2.0);
        assertThat(registry.get(OutboxMetrics.ERRORS).tag("stage", "sweep").counter().count()).isEqualTo(1.0);
    }

    @Test
    void 합친_적체는_양쪽_중_더_오래된_시각을_쓴다() {
        AdmissionOutboxRelay.Backlog merged = AdmissionOutboxRelay.Backlog.EMPTY
                .plus(new AdmissionOutboxRelay.Backlog(2, 5_000))
                .plus(new AdmissionOutboxRelay.Backlog(1, 3_000))
                .plus(AdmissionOutboxRelay.Backlog.EMPTY);

        assertThat(merged.size()).isEqualTo(3);
        assertThat(merged.oldestMillis()).isEqualTo(3_000);
    }

    private double age() {
        return registry.get(OutboxMetrics.OLDEST_AGE).timeGauge().value(TimeUnit.SECONDS);
    }

    static class MutableClock extends Clock {
        long now;

        MutableClock(long now) {
            this.now = now;
        }

        @Override
        public long millis() {
            return now;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
