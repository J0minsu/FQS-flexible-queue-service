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

    ;

    private final int status;
    private final String code;
    private final String message;
}
