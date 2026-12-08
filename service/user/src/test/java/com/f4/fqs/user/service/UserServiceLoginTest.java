package com.f4.fqs.user.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.user.dto.IAM.CreateAccountRequest;
import com.f4.fqs.user.dto.ROOT.LogInRequestDto;
import com.f4.fqs.user.dto.ROOT.SignUpRequestDto;
import com.f4.fqs.user.exception.UserErrorCode;
import com.f4.fqs.user.model.RootUser;
import com.f4.fqs.user.repository.IAMRepository;
import com.f4.fqs.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserServiceLoginTest {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final IAMRepository iamRepository = mock(IAMRepository.class);
    private final UserService service = new UserService(userRepository, iamRepository, encoder);

    private static LogInRequestDto login(String email, String password) {
        LogInRequestDto dto = new LogInRequestDto();
        ReflectionTestUtils.setField(dto, "email", email);
        ReflectionTestUtils.setField(dto, "password", password);
        return dto;
    }

    @Test
    void 없는_이메일과_틀린_비밀번호는_같은_에러로_응답한다() {
        RootUser user = new RootUser(encoder.encode("right"), new SignUpRequestDto("f4", "leader", "a@f4.com", "right"));
        when(userRepository.findByEmail("a@f4.com")).thenReturn(Optional.of(user));
        when(userRepository.findByEmail("none@f4.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.login(login("none@f4.com", "right")))
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(UserErrorCode.INVALID_CREDENTIALS);
        assertThatThrownBy(() -> service.login(login("a@f4.com", "wrong")))
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(UserErrorCode.INVALID_CREDENTIALS);
    }

    @Test
    void 없는_그룹에_IAM을_만들면_500_대신_그룹_없음() {
        when(iamRepository.existsByEmail(any())).thenReturn(false);
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        CreateAccountRequest request = new CreateAccountRequest();
        ReflectionTestUtils.setField(request, "email", "iam@f4.com");
        ReflectionTestUtils.setField(request, "password", "pw");
        ReflectionTestUtils.setField(request, "name", "iam");
        ReflectionTestUtils.setField(request, "groupId", 99L);

        assertThatThrownBy(() -> service.createAccount(request))
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(UserErrorCode.GROUP_NOT_FOUND);
    }
}
