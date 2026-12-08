package com.f4.fqs.auth.client;

import com.f4.fqs.auth.exception.AuthErrorCode;
import com.f4.fqs.commons.domain.exception.BusinessException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UserServiceErrorDecoderTest {

    private final UserServiceErrorDecoder decoder = new UserServiceErrorDecoder();

    private static Response response(int status, String body) {
        Request request = Request.create(Request.HttpMethod.POST, "http://user-service/user/signup",
                Map.of(), null, StandardCharsets.UTF_8, null);
        return Response.builder().status(status).request(request)
                .body(body, StandardCharsets.UTF_8).headers(Map.of()).build();
    }

    @Test
    void user_서비스의_에러_코드와_메시지를_그대로_전달한다() {
        Exception e = decoder.decode("signup", response(409,
                "{\"success\":\"false\",\"code\":\"USER_001\",\"msg\":\"이미 가입된 이메일입니다.\"}"));

        assertThat(e).isInstanceOf(BusinessException.class);
        var code = ((BusinessException) e).getErrorCode();
        assertThat(code.getStatus()).isEqualTo(409);
        assertThat(code.getCode()).isEqualTo("USER_001");
        assertThat(code.getMessage()).isEqualTo("이미 가입된 이메일입니다.");
    }

    @Test
    void 본문을_읽을_수_없거나_5xx면_사용자_서비스_장애로_처리한다() {
        assertThat(((BusinessException) decoder.decode("signup", response(500, "oops"))).getErrorCode())
                .isEqualTo(AuthErrorCode.USER_SERVICE_UNAVAILABLE);
        assertThat(((BusinessException) decoder.decode("signup", response(400, "not json"))).getErrorCode())
                .isEqualTo(AuthErrorCode.USER_SERVICE_UNAVAILABLE);
    }
}
