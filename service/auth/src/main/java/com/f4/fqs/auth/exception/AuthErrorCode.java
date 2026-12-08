package com.f4.fqs.auth.exception;

import com.f4.fqs.commons.domain.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements ErrorCode {

    // Common
    INVALID_INPUT_VALUE(400, "COMMON_0001", "잘못된 입력 값입니다. - auth"),
    INTERNAL_SERVER_ERROR(500, "COMMON_002", "서버 에러입니다. - auth"),

    // Security
    NOT_AUTHORIZATION(403, "SECURITY_001", "권한이 없습니다. - auth"),

    // user 서비스가 원인을 알려 주면 그 코드(USER_xxx)를 그대로 전달하고, 연결 실패나 5xx 일 때만 이걸 써요.
    USER_SERVICE_UNAVAILABLE(503, "AUTH_004", "사용자 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    private final int status;
    private final String code;
    private final String message;
}
