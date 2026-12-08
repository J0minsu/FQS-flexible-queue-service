package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPolicy;
import com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 조건부 UPDATE 로 용량을 지키는지 H2(MySQL 모드)로 확인해요. 실제 운영은 MySQL 이에요.
 * {@code @Transactional(MANDATORY)} 는 프록시가 없는 여기서는 동작하지 않아서, TransactionTemplate 으로 직접 감싸요.
 */
class CapacityLedgerTest {

    private static final Instant START = Instant.parse("2027-01-20T10:00:00Z");
    private static final List<Instant> ONE_HOUR = ReservationPolicy.buckets(START, START.plus(Duration.ofHours(1)));

    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private CapacityLedger ledger;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE capacity_buckets (owner_id BIGINT NOT NULL, bucket_start TIMESTAMP NOT NULL, "
                + "used_units INT NOT NULL, PRIMARY KEY (owner_id, bucket_start))");
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        ledger = new CapacityLedger(jdbc);
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("SHUTDOWN");
    }

    private void reserve(long tenant, List<Instant> buckets, int units) {
        tx.executeWithoutResult(s -> ledger.reserve(tenant, buckets, units, 20, 6));
    }

    @Test
    void 예약하면_전체와_고객_버킷에_같이_쌓인다() {
        reserve(7L, ONE_HOUR, 4);

        assertThat(ledger.usage(0L, START, START.plus(Duration.ofHours(2)))).hasSize(4).containsValue(4);
        assertThat(ledger.usage(7L, START, START.plus(Duration.ofHours(2)))).hasSize(4).containsValue(4);
    }

    @Test
    void 고객_한도_30퍼센트를_넘으면_거절하고_아무것도_바뀌지_않는다() {
        reserve(7L, ONE_HOUR, 4);

        assertThatThrownBy(() -> reserve(7L, ONE_HOUR, 4))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.TENANT_LIMIT_EXCEEDED);
        // 전체 버킷에 먼저 더했던 4 단위도 롤백돼서 그대로 4 예요.
        assertThat(ledger.usage(0L, START, START.plus(Duration.ofHours(1))).values()).containsOnly(4);
    }

    @Test
    void 구간_중_한_버킷만_꽉_차도_전체를_거절한다() {
        // 마지막 15분 버킷만 다른 고객들이 채워 둠 (6 + 6 + 6 + 2 = 20)
        List<Instant> lastBucket = List.of(ONE_HOUR.get(3));
        reserve(1L, lastBucket, 6);
        reserve(2L, lastBucket, 6);
        reserve(3L, lastBucket, 6);
        reserve(4L, lastBucket, 2);

        assertThatThrownBy(() -> reserve(7L, ONE_HOUR, 1))
                .extracting("errorCode").isEqualTo(QueueErrorCode.CAPACITY_EXHAUSTED);
        assertThat(ledger.usage(0L, START, ONE_HOUR.get(3))).as("앞 버킷 3개는 롤백돼서 행도 없음").isEmpty();
    }

    @Test
    void 마지막_용량을_동시에_잡아도_전체_용량을_넘지_않는다() throws Exception {
        // 20 단위를 서로 다른 고객 12명이 4 단위씩 동시에 노려요. 5명만 성공해야 해요.
        int clients = 12;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        CountDownLatch ready = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger full = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < clients; i++) {
            long tenant = 100 + i;
            futures.add(pool.submit(() -> {
                ready.await();
                try {
                    reserve(tenant, ONE_HOUR, 4);
                    success.incrementAndGet();
                } catch (BusinessException e) {
                    if (e.getErrorCode() == QueueErrorCode.CAPACITY_EXHAUSTED) full.incrementAndGet();
                }
                return null;
            }));
        }
        ready.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(success.get()).isEqualTo(5);
        assertThat(full.get()).isEqualTo(7);
        assertThat(ledger.usage(0L, START, START.plus(Duration.ofHours(1))).values()).containsOnly(20);
    }

    @Test
    void 취소하면_용량을_돌려준다() {
        reserve(7L, ONE_HOUR, 4);

        tx.executeWithoutResult(s -> ledger.release(7L, ONE_HOUR, 4));

        assertThat(ledger.usage(0L, START, START.plus(Duration.ofHours(1))).values()).containsOnly(0);
        assertThat(ledger.usage(7L, START, START.plus(Duration.ofHours(1))).values()).containsOnly(0);
    }
}
