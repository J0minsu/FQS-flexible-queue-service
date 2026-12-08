package com.f4.fqs.user.exception;

import com.f4.fqs.commons.domain.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements ErrorCode {

    // Common
    INVALID_INPUT_VALUE(400, "COMMON_0001", "잘못된 입력 값입니다. - user"),
    INTERNAL_SERVER_ERROR(500, "COMMON_002", "서버 에러입니다. - user"),

    // Security
    NOT_AUTHORIZATION(403, "SECURITY_001", "권한이 없습니다. - user"),

    //User
    EMAIL_ALREADY_EXISTS(409, "USER_001", "이미 가입된 이메일입니다."),
    // 이메일이 없는 경우와 비밀번호가 틀린 경우를 같은 응답으로 줘요. 다르게 주면 가입된 이메일을 알아낼 수 있어요.
    INVALID_CREDENTIALS(401, "USER_002", "이메일 또는 비밀번호가 올바르지 않습니다."),
    GROUP_NOT_FOUND(404, "USER_003", "존재하지 않는 그룹입니다.");


    private final int status;
    private final String code;
    private final String message;

}
