package com.f4.fqs.queue.presentation.exception;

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
    NOT_EXIST_WAITING_INFO(400, "QUEUE_001", "대기열에 존재하지 않는 사용자입니다"),
    CONSUME_SIZE_MUST_BE_OVER_ZERO(400, "QUEUE_002", "대기열 소모 크기는 양수여야 합니다"),
    ALREADY_ADMITTED(409, "QUEUE_003", "이미 입장 처리된 사용자입니다"),
    QUEUE_NOT_FOUND(404, "QUEUE_004", "존재하지 않거나 종료된 대기열입니다"),
    QUEUE_NOT_ACCEPTING(409, "QUEUE_005", "지금은 대기열에 들어갈 수 없습니다"),
    QUEUE_FULL(429, "QUEUE_006", "대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요"),
    CONSUME_SIZE_TOO_LARGE(400, "QUEUE_007", "한 번에 입장시킬 수 있는 인원을 넘었습니다"),
    QUEUE_NOT_CONSUMABLE(409, "QUEUE_008", "지금은 입장 처리를 할 수 없는 대기열입니다"),
;

    private final int status;
    private final String code;
    private final String message;
}
