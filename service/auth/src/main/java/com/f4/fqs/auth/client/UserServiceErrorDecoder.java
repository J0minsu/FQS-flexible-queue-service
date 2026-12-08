package com.f4.fqs.auth.client;

import com.f4.fqs.auth.exception.AuthErrorCode;
import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.Response;
import feign.codec.ErrorDecoder;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;

/**
 * user 서비스가 돌려준 에러(4xx, 본문 {code, msg})를 그대로 BusinessException 으로 바꿔요.
 * 그래서 "이미 가입된 이메일", "이메일 또는 비밀번호가 올바르지 않음" 같은 원인이 클라이언트까지 전달돼요.
 * 본문을 읽을 수 없거나 5xx 면 auth 의 기본 에러로 처리해요.
 */
@Slf4j
public class UserServiceErrorDecoder implements ErrorDecoder {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public Exception decode(String methodKey, Response response) {
        int status = response.status();
        if (status >= 400 && status < 500 && response.body() != null) {
            try (InputStream body = response.body().asInputStream()) {
                JsonNode json = objectMapper.readTree(body);
                String code = json.path("code").asText(null);
                String msg = json.path("msg").asText(null);
                if (code != null && msg != null) {
                    return new BusinessException(new RemoteErrorCode(status, code, msg));
                }
            } catch (Exception e) {
                log.warn("Failed to read user-service error body ({}): {}", methodKey, e.getMessage());
            }
        }
        log.error("user-service call failed: {} -> HTTP {}", methodKey, status);
        return new BusinessException(AuthErrorCode.USER_SERVICE_UNAVAILABLE);
    }

    record RemoteErrorCode(int status, String code, String message) implements ErrorCode {
        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public String getCode() {
            return code;
        }

        @Override
        public String getMessage() {
            return message;
        }
    }
}
