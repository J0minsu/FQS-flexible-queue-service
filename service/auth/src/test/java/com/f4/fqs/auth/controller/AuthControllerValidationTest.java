package com.f4.fqs.auth.controller;

import com.f4.fqs.auth.dto.IAM.CreateAccountRequest;
import com.f4.fqs.auth.jwt.JwtAuthentication;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

class AuthControllerValidationTest {

    @Test
    void createIAM_요청_본문은_검증을_거친다() throws Exception {
        Method method = AuthController.class.getMethod("creatIAMAccount", CreateAccountRequest.class, JwtAuthentication.class);

        assertThat(method.getParameters()[0].isAnnotationPresent(Valid.class)).isTrue();
    }

    @Test
    void 빈_IAM_생성_요청은_검증에_걸린다() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

        assertThat(validator.validate(new CreateAccountRequest()))
                .extracting(v -> v.getPropertyPath().toString())
                .containsExactlyInAnyOrder("name", "email", "password");
    }
}
