package com.f4.fqs.commons.domain.queue;

/**
 * 큐 상태 머신.
 * <pre>
 * 공유 티어:  RESERVED → ACTIVE → CLOSING → ENDED
 * 전용 티어:  PROVISIONING → ACTIVE → CLOSING → ENDED   (프로비저닝 실패 시 FAILED)
 * </pre>
 * 예약 없이 바로 만든 큐는 ACTIVE 로 시작하고 닫으면 ENDED 예요. 예약 큐는 queue_manage 의 ReservationScheduler 가 시각에 맞춰 옮겨요.
 */
public enum QueueStatus {
    RESERVED,
    PROVISIONING,
    ACTIVE,
    CLOSING,
    ENDED,
    FAILED;

    /** 새 대기자를 받을 수 있는지 */
    public boolean acceptsEnqueue() {
        return this == ACTIVE;
    }

    /** 대기자를 입장시킬(consume) 수 있는지. 입장 마감(CLOSING) 뒤에도 남은 대기자는 소화해요. */
    public boolean acceptsConsume() {
        return this == ACTIVE || this == CLOSING;
    }

    public boolean isTerminal() {
        return this == ENDED || this == FAILED;
    }

    public boolean canTransitionTo(QueueStatus next) {
        return switch (this) {
            case RESERVED -> next == ACTIVE || next == ENDED;
            case PROVISIONING -> next == ACTIVE || next == FAILED || next == ENDED;
            case ACTIVE -> next == CLOSING || next == ENDED;
            case CLOSING -> next == ENDED;
            case ENDED, FAILED -> false;
        };
    }
}
