package com.f4.fqs.queue_manage.infrastructure.aop;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue_manage.application.service.QueueService;
import com.f4.fqs.queue_manage.presentation.controller.QueueController;
import com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AuthorizationAspectTest {

    private final QueueService queueService = mock(QueueService.class);

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    private QueueController proxiedController() {
        AspectJProxyFactory factory = new AspectJProxyFactory(new QueueController(queueService));
        factory.setProxyTargetClass(true);
        factory.addAspect(new AuthorizationAspect());
        return factory.getProxy();
    }

    private void requestWithRoles(String roles) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (roles != null) request.addHeader("X-User-Roles", roles);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @Test
    void HttpServletRequest_인자가_없는_closeQueue_도_ROOT_가_아니면_거부한다() {
        requestWithRoles("ROLE_IAM");

        assertThatThrownBy(() -> proxiedController().closeQueue(1L, 7L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(QueueErrorCode.NOT_AUTHORIZATION);
        verifyNoInteractions(queueService);
    }

    @Test
    void 역할_헤더가_없으면_거부한다() {
        requestWithRoles(null);

        assertThatThrownBy(() -> proxiedController().closeQueue(1L, 7L)).isInstanceOf(BusinessException.class);
    }

    @Test
    void ROOT_는_통과한다() {
        requestWithRoles("ROLE_ROOT");

        assertThatCode(() -> proxiedController().closeQueue(1L, 7L)).doesNotThrowAnyException();
        verify(queueService).closeQueue(1L, 7L);
    }
}
