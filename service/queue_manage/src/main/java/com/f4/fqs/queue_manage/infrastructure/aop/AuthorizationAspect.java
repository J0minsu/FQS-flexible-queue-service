package com.f4.fqs.queue_manage.infrastructure.aop;

import com.f4.fqs.commons.domain.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.NOT_AUTHORIZATION;

@Aspect
@Component
public class AuthorizationAspect {

    /**
     * 요청 헤더는 메서드 인자가 아니라 현재 요청 컨텍스트에서 읽어요.
     * 예전에는 포인트컷이 args(.., httpRequest) 라서 HttpServletRequest 를 마지막 인자로 받지 않는
     * 메서드(closeQueue)에는 애노테이션을 붙여도 검사가 걸리지 않았어요.
     */
    @Around("@annotation(authorizationRequired)")
    public Object checkAuthorization(ProceedingJoinPoint joinPoint, AuthorizationRequired authorizationRequired) throws Throwable {
        String rolesHeader = currentRequest() == null ? null : currentRequest().getHeader("X-User-Roles");

        if (!hasRequiredRole(rolesHeader, authorizationRequired.value())) {
            throw new BusinessException(NOT_AUTHORIZATION);
        }

        return joinPoint.proceed();
    }

    private HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes.getRequest()
                : null;
    }

    private boolean hasRequiredRole(String rolesHeader, String[] requiredRoles) {
        if (rolesHeader == null || rolesHeader.isEmpty()) {
            return false;
        }

        String[] userRoles = rolesHeader.split(","); // 역할이 여러 개일 경우 ,로 구분
        for (String role : requiredRoles) {
            for (String userRole : userRoles) {
                if (userRole.trim().equals(role)) {
                    return true;
                }
            }
        }
        return false;
    }
}
