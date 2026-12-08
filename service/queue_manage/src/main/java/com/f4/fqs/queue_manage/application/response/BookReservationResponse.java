package com.f4.fqs.queue_manage.application.response;

/**
 * 예약 응답. 예약과 동시에 RESERVED 큐가 만들어져서 queueId 와 secretKey 를 바로 받아요 (SDK 연동을 미리 해 둘 수 있게).
 * secretKey 원문은 이 응답에서 한 번만 보여 줘요.
 */
public record BookReservationResponse(
        ReservationResponse reservation,
        String secretKey
) {
}
