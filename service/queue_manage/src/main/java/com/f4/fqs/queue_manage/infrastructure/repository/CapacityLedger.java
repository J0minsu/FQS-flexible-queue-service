package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue_manage.domain.reservation.CapacityBucket;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.CAPACITY_EXHAUSTED;
import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.TENANT_LIMIT_EXCEEDED;

/**
 * 15분 버킷 용량 장부. "마지막 슬롯" 동시성은 조건부 UPDATE 한 문장으로 막아요.
 * <pre>
 * UPDATE capacity_buckets SET used_units = used_units + :units
 *  WHERE owner_id = :owner AND bucket_start IN [start, end) AND used_units + :units <= :limit
 * </pre>
 * 바뀐 행 수가 버킷 수보다 적으면 어느 버킷이 꽉 찬 거라서 예외를 던지고, 호출자의 트랜잭션이 통째로 롤백돼요.
 * 행 잠금은 기본 키 순서로 잡혀서, 겹치는 구간을 동시에 예약해도 한쪽이 기다렸다가 갱신된 값을 보고 판단해요.
 * <p>
 * 버킷 행은 처음 쓰일 때 {@code INSERT IGNORE} 로 0 부터 만들어요 (MySQL 문법, 테스트는 H2 MySQL 모드).
 */
@Repository
@RequiredArgsConstructor
public class CapacityLedger {

    private final JdbcTemplate jdbc;

    /** 전체 용량과 고객 한도를 한 번에 차감해요. 둘 중 하나라도 모자라면 아무것도 바뀌지 않아요 (트랜잭션 필수). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(long tenantId, List<Instant> buckets, int units, int capacityUnits, int tenantLimitUnits) {
        // 전체(owner 0) 먼저, 고객 다음. 모든 예약이 같은 순서로 잠가서 교착을 줄여요.
        add(CapacityBucket.SHARED_TIER_OWNER, buckets, units, capacityUnits, CAPACITY_EXHAUSTED);
        add(tenantId, buckets, units, tenantLimitUnits, TENANT_LIMIT_EXCEEDED);
    }

    /** 취소할 때 용량을 돌려줘요. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(long tenantId, List<Instant> buckets, int units) {
        for (long owner : new long[]{CapacityBucket.SHARED_TIER_OWNER, tenantId}) {
            jdbc.update("UPDATE capacity_buckets SET used_units = GREATEST(used_units - ?, 0) "
                            + "WHERE owner_id = ? AND bucket_start >= ? AND bucket_start < ?",
                    units, owner, ts(first(buckets)), ts(last(buckets).plus(ReservationPolicy.BUCKET)));
        }
    }

    /** [from, to) 구간에서 owner 가 쓴 용량. 행이 없는 버킷은 0 이라 결과에 없어요. */
    @Transactional(readOnly = true)
    public Map<Instant, Integer> usage(long ownerId, Instant from, Instant to) {
        Map<Instant, Integer> result = new HashMap<>();
        jdbc.query("SELECT bucket_start, used_units FROM capacity_buckets "
                        + "WHERE owner_id = ? AND bucket_start >= ? AND bucket_start < ?",
                rs -> {
                    result.put(rs.getTimestamp(1).toLocalDateTime().toInstant(ZoneOffset.UTC), rs.getInt(2));
                },
                ownerId, ts(from), ts(to));
        return result;
    }

    private void add(long owner, List<Instant> buckets, int units, int limit, QueueErrorCode whenFull) {
        jdbc.batchUpdate("INSERT IGNORE INTO capacity_buckets (owner_id, bucket_start, used_units) VALUES (?, ?, 0)",
                buckets.stream().map(b -> new Object[]{owner, ts(b)}).toList());

        int updated = jdbc.update("UPDATE capacity_buckets SET used_units = used_units + ? "
                        + "WHERE owner_id = ? AND bucket_start >= ? AND bucket_start < ? AND used_units + ? <= ?",
                units, owner, ts(first(buckets)), ts(last(buckets).plus(ReservationPolicy.BUCKET)), units, limit);

        if (updated != buckets.size()) {
            throw new BusinessException(whenFull);
        }
    }

    /** UTC 벽시계 값으로 저장해요. JVM 시간대가 달라도 같은 값이 들어가요. */
    private static Timestamp ts(Instant instant) {
        return Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    private static Instant first(List<Instant> buckets) {
        return buckets.get(0);
    }

    private static Instant last(List<Instant> buckets) {
        return buckets.get(buckets.size() - 1);
    }
}
