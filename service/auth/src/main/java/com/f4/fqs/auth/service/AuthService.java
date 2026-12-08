package com.f4.fqs.auth.service;

import static com.f4.fqs.auth.exception.AuthErrorCode.*;

import com.f4.fqs.auth.client.UserServiceClient;
import com.f4.fqs.auth.dto.IAM.IAMUserDto;
import com.f4.fqs.auth.dto.IAM.LogInIAMRequestDto;
import com.f4.fqs.auth.dto.ROOT.LogInRequestDto;
import com.f4.fqs.auth.dto.ROOT.SignUpRequestDto;
import com.f4.fqs.auth.dto.ROOT.RootUserDto;
import com.f4.fqs.auth.dto.IAM.CreateAccountRequest;
import com.f4.fqs.auth.jwt.JwtUtil;
import com.f4.fqs.commons.domain.exception.BusinessException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@RequiredArgsConstructor
@Service
public class AuthService {

    private final JwtUtil jwtUtil;
    private final UserServiceClient userServiceClient;

    public String createAccessToken(Long id, Long tenantId, String email, String role) {
        return jwtUtil.createAccessToken(id, tenantId, email, role);
    }


    /** user 서비스의 에러는 UserServiceErrorDecoder 가 원인 그대로 BusinessException 으로 바꿔 줘요. */
    public RootUserDto signup(SignUpRequestDto requestDto) {
        return call(() -> userServiceClient.signup(requestDto).getBody());
    }

    //root 계정 로그인
    public RootUserDto login(LogInRequestDto requestDto) {
        return call(() -> userServiceClient.login(requestDto).getBody());
    }

    //IAM 계정 로그인
    public IAMUserDto login(LogInIAMRequestDto requestDto) {
        return call(() -> userServiceClient.login(requestDto).getBody());
    }

    public IAMUserDto createAccount(CreateAccountRequest request) {

        return call(() -> userServiceClient.creatIAMAccount(request).getBody());
    }

    public List<IAMUserDto> getAllUsers(Long rootId) {
        return call(() -> userServiceClient.getMembers(rootId).getBody());
    }

    /** 에러 디코더가 만든 BusinessException 은 그대로 올리고, 연결 실패 같은 나머지는 503 으로 바꿔요. */
    private static <T> T call(java.util.function.Supplier<T> request) {
        try {
            return request.get();
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("user-service call failed: {}", e.getMessage());
            throw new BusinessException(USER_SERVICE_UNAVAILABLE, e);
        }
    }
}