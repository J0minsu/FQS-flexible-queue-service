package com.f4.fqs.queue_manage.domain.reservation;

public enum ReservationStatus {
    /** 용량을 잡고 큐(RESERVED)를 만든 상태 */
    CONFIRMED,
    /** 고객이 취소해서 용량을 돌려준 상태 */
    CANCELLED
}
