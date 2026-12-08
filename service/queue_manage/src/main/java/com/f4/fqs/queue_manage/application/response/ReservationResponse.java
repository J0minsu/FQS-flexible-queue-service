package com.f4.fqs.queue_manage.application.response;

import com.f4.fqs.queue_manage.domain.reservation.Reservation;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPackage;
import com.f4.fqs.queue_manage.domain.reservation.ReservationStatus;

import java.time.Instant;

/** 예약 조회 응답. 시각은 모두 UTC 예요. */
public record ReservationResponse(
        Long reservationId,
        Long queueId,
        ReservationPackage packageSize,
        int units,
        Instant startAt,
        Instant endAt,
        Instant admissionCloseAt,
        ReservationStatus status
) {
    public static ReservationResponse from(Reservation r) {
        return new ReservationResponse(r.getId(), r.getQueueId(), r.getPackageSize(), r.getUnits(),
                r.getStartAt(), r.getEndAt(), r.getAdmissionCloseAt(), r.getStatus());
    }
}
