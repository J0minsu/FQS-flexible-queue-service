package com.f4.fqs.queue_manage.domain.reservation;

import com.f4.fqs.commons.domain.exception.BusinessException;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.*;

/**
 * 예약 정책 (architecture.md "예약 정책", 결정 로그). 시간은 전부 UTC {@link Instant} 로 다뤄요.
 * <ul>
 *   <li>시작과 끝은 15분 단위, 운영 시간 30분~24시간, 시작은 미래여야 해요.</li>
 *   <li>공유 티어 전체 용량은 설정값(기본 20 단위), 고객 한 명은 같은 시간대에 그 30%까지.</li>
 *   <li>입장 마감은 기본 운영 시간의 10%, 5~30분 범위. 고객이 그 범위 안에서 정할 수 있어요.</li>
 *   <li>시작 7일 이내에는 취소할 수 없어요.</li>
 * </ul>
 */
public class ReservationPolicy {

    public static final Duration BUCKET = Duration.ofMinutes(15);
    public static final Duration MIN_DURATION = Duration.ofMinutes(30);
    public static final Duration MAX_DURATION = Duration.ofHours(24);
    public static final Duration CANCEL_LOCK = Duration.ofDays(7);
    public static final Duration MIN_ADMISSION_CLOSE = Duration.ofMinutes(5);
    public static final Duration MAX_ADMISSION_CLOSE = Duration.ofMinutes(30);
    /** 가용량 조회 한 번에 볼 수 있는 최대 범위. 버킷 수로 2,976개. */
    public static final Duration MAX_AVAILABILITY_RANGE = Duration.ofDays(31);

    private final int capacityUnits;
    private final int tenantLimitUnits;

    public ReservationPolicy(int capacityUnits, double tenantShare) {
        if (capacityUnits <= 0) {
            throw new IllegalArgumentException("capacityUnits must be positive");
        }
        this.capacityUnits = capacityUnits;
        // 30% 를 내림하되 최소 1 단위는 예약할 수 있게 해요.
        this.tenantLimitUnits = Math.max(1, (int) Math.floor(capacityUnits * tenantShare));
    }

    public int capacityUnits() {
        return capacityUnits;
    }

    public int tenantLimitUnits() {
        return tenantLimitUnits;
    }

    /** 예약 시간대가 정책에 맞는지 확인해요. 맞지 않으면 사유별 에러를 던져요. */
    public void validateWindow(Instant startAt, Instant endAt, Instant now) {
        if (startAt == null || endAt == null) {
            throw new BusinessException(RESERVATION_TIME_REQUIRED);
        }
        if (!isAligned(startAt) || !isAligned(endAt)) {
            throw new BusinessException(RESERVATION_NOT_ALIGNED);
        }
        if (!startAt.isAfter(now)) {
            throw new BusinessException(RESERVATION_IN_PAST);
        }
        Duration duration = Duration.between(startAt, endAt);
        if (duration.compareTo(MIN_DURATION) < 0 || duration.compareTo(MAX_DURATION) > 0) {
            throw new BusinessException(RESERVATION_DURATION_OUT_OF_RANGE);
        }
    }

    /** 패키지 하나가 고객 한도를 넘지 않는지. 설정으로 전체 용량을 아주 작게 잡은 경우에만 걸려요. */
    public void validatePackage(ReservationPackage pkg) {
        if (pkg == null) {
            throw new BusinessException(RESERVATION_PACKAGE_REQUIRED);
        }
        if (pkg.units() > tenantLimitUnits) {
            throw new BusinessException(TENANT_LIMIT_EXCEEDED);
        }
    }

    /**
     * 입장 마감 시각을 정해요. 비우면 운영 시간의 10% 를 5~30분으로 맞춘 값, 주면 5~30분 안이어야 해요.
     * 예: 3시간 운영이면 18분 전, 30분 운영이면 5분 전.
     */
    public Instant admissionCloseAt(Instant startAt, Instant endAt, Integer requestedMinutes) {
        Duration duration = Duration.between(startAt, endAt);
        Duration before;
        if (requestedMinutes == null) {
            before = clamp(duration.dividedBy(10), MIN_ADMISSION_CLOSE, MAX_ADMISSION_CLOSE).truncatedTo(ChronoUnit.MINUTES);
        } else {
            before = Duration.ofMinutes(requestedMinutes);
            if (before.compareTo(MIN_ADMISSION_CLOSE) < 0 || before.compareTo(MAX_ADMISSION_CLOSE) > 0) {
                throw new BusinessException(INVALID_ADMISSION_CLOSE);
            }
        }
        return endAt.minus(before);
    }

    /** 시작 7일 이내면 취소할 수 없어요. 정확히 7일 전까지는 돼요. */
    public boolean canCancel(Instant startAt, Instant now) {
        return !now.plus(CANCEL_LOCK).isAfter(startAt);
    }

    /** [startAt, endAt) 를 덮는 15분 버킷의 시작 시각들. */
    public static List<Instant> buckets(Instant startAt, Instant endAt) {
        List<Instant> result = new ArrayList<>();
        for (Instant t = startAt; t.isBefore(endAt); t = t.plus(BUCKET)) {
            result.add(t);
        }
        return result;
    }

    public static boolean isAligned(Instant t) {
        return t.getEpochSecond() % BUCKET.toSeconds() == 0 && t.getNano() == 0;
    }

    private static Duration clamp(Duration value, Duration min, Duration max) {
        if (value.compareTo(min) < 0) return min;
        if (value.compareTo(max) > 0) return max;
        return value;
    }
}
