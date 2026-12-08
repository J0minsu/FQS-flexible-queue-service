package com.f4.fqs.queue_manage.application.response;

import java.time.Instant;
import java.util.List;

/**
 * 시간대별 남은 용량. 예약 화면(D4)의 타임라인 색 표시용이에요.
 *
 * @param capacityUnits    공유 티어 전체 단위 수
 * @param tenantLimitUnits 이 고객이 한 시간대에 잡을 수 있는 최대 단위 수 (전체의 30%)
 * @param buckets          15분 버킷별 남은 단위. {@code bookableUnits} 는 전체 잔여와 내 한도 잔여 중 작은 값이에요.
 */
public record AvailabilityResponse(
        int capacityUnits,
        int tenantLimitUnits,
        List<Bucket> buckets
) {
    public record Bucket(Instant start, int remainingUnits, int bookableUnits) {
    }
}
