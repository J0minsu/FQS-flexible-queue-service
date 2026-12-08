package com.f4.fqs.queue_manage.domain.reservation;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 15분 버킷별 사용 용량. {@code ownerId = 0} 은 공유 티어 전체, 그 외는 tenantId 예요.
 * <p>
 * 값은 {@link com.f4.fqs.queue_manage.infrastructure.repository.CapacityLedger} 가 조건부 UPDATE 로만 바꿔요.
 * 엔티티로 둔 건 hbm2ddl 이 테이블을 만들게 하려는 거예요 (마이그레이션 SQL 도 docs/migrations 에 있어요).
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "capacity_buckets")
@IdClass(CapacityBucket.Key.class)
public class CapacityBucket {

    public static final long SHARED_TIER_OWNER = 0L;

    @Id
    @Column(name = "owner_id")
    private Long ownerId;

    /** 버킷 시작 시각 (UTC) */
    @Id
    @Column(name = "bucket_start")
    private LocalDateTime bucketStart;

    @Column(name = "used_units", nullable = false)
    private int usedUnits;

    /** 복합 키. JPA 규칙상 기본 생성자와 equals/hashCode 가 필요해요. */
    @NoArgsConstructor
    @lombok.EqualsAndHashCode
    public static class Key implements Serializable {
        private Long ownerId;
        private LocalDateTime bucketStart;
    }
}
