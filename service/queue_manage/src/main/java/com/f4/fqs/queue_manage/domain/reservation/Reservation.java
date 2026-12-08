package com.f4.fqs.queue_manage.domain.reservation;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue_manage.domain.model.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.RESERVATION_ALREADY_CANCELLED;

/**
 * 공유 티어 예약 한 건. 예약하는 순간 RESERVED 상태의 큐를 만들고 queueId 를 연결해요 (결정 로그).
 * <p>
 * 시각 컬럼은 UTC 기준 벽시계 값({@link LocalDateTime})으로 저장해요. JVM/DB 시간대 설정에 따라 값이 바뀌지 않게
 * 변환은 이 클래스 안에서만 하고, 밖에는 {@link Instant} 로 보여 줘요.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "reservations", indexes = {
        @Index(name = "idx_reservations_tenant", columnList = "tenant_id"),
        @Index(name = "idx_reservations_start", columnList = "start_at_utc")
})
public class Reservation extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "reservation_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false, unique = true)
    private Long queueId;

    @Enumerated(EnumType.STRING)
    @Column(name = "package_size", nullable = false, length = 4)
    private ReservationPackage packageSize;

    @Column(nullable = false)
    private int units;

    @Column(name = "start_at_utc", nullable = false)
    private LocalDateTime startAtUtc;

    @Column(nullable = false)
    private LocalDateTime endAtUtc;

    @Column(nullable = false)
    private LocalDateTime admissionCloseAtUtc;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReservationStatus status;

    private LocalDateTime cancelledAtUtc;

    public Reservation(Long tenantId, Long createdBy, Long queueId, ReservationPackage packageSize,
                       Instant startAt, Instant endAt, Instant admissionCloseAt) {
        this.tenantId = tenantId;
        this.createdBy = createdBy;
        this.queueId = queueId;
        this.packageSize = packageSize;
        this.units = packageSize.units();
        this.startAtUtc = toUtc(startAt);
        this.endAtUtc = toUtc(endAt);
        this.admissionCloseAtUtc = toUtc(admissionCloseAt);
        this.status = ReservationStatus.CONFIRMED;
    }

    public Instant getStartAt() {
        return toInstant(startAtUtc);
    }

    public Instant getEndAt() {
        return toInstant(endAtUtc);
    }

    public Instant getAdmissionCloseAt() {
        return toInstant(admissionCloseAtUtc);
    }

    public Instant getCancelledAt() {
        return cancelledAtUtc == null ? null : toInstant(cancelledAtUtc);
    }

    public boolean isOwnedBy(Long tenantId) {
        return this.tenantId.equals(tenantId);
    }

    public void cancel(Instant now) {
        if (status == ReservationStatus.CANCELLED) {
            throw new BusinessException(RESERVATION_ALREADY_CANCELLED);
        }
        this.status = ReservationStatus.CANCELLED;
        this.cancelledAtUtc = toUtc(now);
    }

    static LocalDateTime toUtc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant toInstant(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC);
    }
}
