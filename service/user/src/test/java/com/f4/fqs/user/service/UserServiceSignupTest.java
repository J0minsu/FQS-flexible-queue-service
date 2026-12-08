package com.f4.fqs.user.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.user.dto.ROOT.SignUpRequestDto;
import com.f4.fqs.user.exception.UserErrorCode;
import com.f4.fqs.user.model.RootUser;
import com.f4.fqs.user.repository.IAMRepository;
import com.f4.fqs.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UserServiceSignupTest {

    @Test
    void 동시_가입으로_unique_제약에_걸리면_이메일_중복_에러로_바꾼다() {
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.existsByEmail("a@f4.com")).thenReturn(false); // 확인할 때는 아직 없었지만
        when(userRepository.saveAndFlush(any(RootUser.class)))               // 저장 직전에 다른 요청이 먼저 저장함
                .thenThrow(new DataIntegrityViolationException("Duplicate entry"));
        UserService service = new UserService(userRepository, mock(IAMRepository.class), new BCryptPasswordEncoder(4));

        assertThatThrownBy(() -> service.signup(new SignUpRequestDto("f4", "leader", "a@f4.com", "pw")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(UserErrorCode.EMAIL_ALREADY_EXISTS);
    }
}
