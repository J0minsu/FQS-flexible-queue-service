package com.f4.fqs.queue_manage.presentation.exception;

import com.f4.fqs.commons.domain.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum QueueErrorCode implements ErrorCode {
    // Common
    INVALID_INPUT_VALUE(400, "COMMON_0001", "잘못된 입력 값입니다."),
    INTERNAL_SERVER_ERROR(500, "COMMON_002", "서버 에러입니다."),

    // Security
    NOT_AUTHORIZATION(403, "SECURITY_001", "권한이 없습니다."),

    // Queue
    QUEUE_NOT_FOUND(404, "QUEUE_002", "존재하지 않는 대기열입니다."),
    INVALID_QUEUE_STATUS_TRANSITION(409, "QUEUE_006", "지금 상태에서는 할 수 없는 작업입니다."),

    // Reservation (공유 티어 예약)
    RESERVATION_TIME_REQUIRED(400, "RESERVATION_001", "예약 시작과 종료 시각이 필요합니다."),
    RESERVATION_NOT_ALIGNED(400, "RESERVATION_002", "예약 시각은 15분 단위(00, 15, 30, 45분)여야 합니다."),
    RESERVATION_IN_PAST(400, "RESERVATION_003", "이미 지난 시각은 예약할 수 없습니다."),
    RESERVATION_DURATION_OUT_OF_RANGE(400, "RESERVATION_004", "운영 시간은 30분 이상 24시간 이하여야 합니다."),
    INVALID_ADMISSION_CLOSE(400, "RESERVATION_005", "입장 마감은 종료 5분 전부터 30분 전 사이여야 합니다."),
    RESERVATION_PACKAGE_REQUIRED(400, "RESERVATION_006", "패키지(S, M, L)를 골라야 합니다."),
    CAPACITY_EXHAUSTED(409, "RESERVATION_007", "그 시간대의 공유 용량이 부족합니다. 다른 시간대나 독립 인스턴스를 고려해 주세요."),
    TENANT_LIMIT_EXCEEDED(409, "RESERVATION_008", "같은 시간대에 예약할 수 있는 한도(공유 용량의 30%)를 넘었습니다."),
    RESERVATION_NOT_FOUND(404, "RESERVATION_009", "존재하지 않는 예약입니다."),
    CANCEL_NOT_ALLOWED(409, "RESERVATION_010", "운영 시작 7일 이내에는 취소할 수 없습니다."),
    RESERVATION_ALREADY_CANCELLED(409, "RESERVATION_011", "이미 취소된 예약입니다."),
    INVALID_AVAILABILITY_RANGE(400, "RESERVATION_012", "조회 구간은 15분 단위이고 31일 이하여야 합니다."),

    ;

    private final int status;
    private final String code;
    private final String message;
}
