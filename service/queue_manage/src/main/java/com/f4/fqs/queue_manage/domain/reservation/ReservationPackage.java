package com.f4.fqs.queue_manage.domain.reservation;

/**
 * 공유 티어 패키지. 1 단위 = 초당 입장 15명 + 동시 대기자 7,500명 (결정 로그).
 * L 보다 큰 규모는 공유 티어에서 받지 않고 독립 인스턴스로 안내해요.
 */
public enum ReservationPackage {
    S(1),
    M(2),
    L(4);

    public static final int ADMITS_PER_SECOND_PER_UNIT = 15;
    public static final int MAX_WAITING_PER_UNIT = 7_500;

    private final int units;

    ReservationPackage(int units) {
        this.units = units;
    }

    public int units() {
        return units;
    }

    public int maxWaiting() {
        return units * MAX_WAITING_PER_UNIT;
    }

    public int admitsPerSecond() {
        return units * ADMITS_PER_SECOND_PER_UNIT;
    }
}
