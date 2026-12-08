package com.f4.fqs.gateway.config;

import com.f4.fqs.gateway.security.GatewayAuthenticationFilter;
import com.f4.fqs.gateway.security.QueueSecretKeyValidator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

import java.util.List;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    static final List<String> WHITE_LIST = List.of(
            "/auth/signup", //회원가입
            "/auth/login/root", //로그인
            "/auth/login/iam", //로그인
            "/routes/refresh-routes", //route 갱신
            "/api/queue/validate",// 큐 유효성 검사 API endpoint
            "/actuator/health"
    );

    @Bean
    public SecurityWebFilterChain securityFilterChain(ServerHttpSecurity http,
                                                      @Value("${service.jwt.secret-key}") String jwtSecretKey,
                                                      QueueSecretKeyValidator queueSecretKeyValidator) {
        http
                .csrf(ServerHttpSecurity.CsrfSpec::disable) // csrf 비활성화
                .addFilterAt(
                        new GatewayAuthenticationFilter(WHITE_LIST, jwtSecretKey, queueSecretKeyValidator),
                        SecurityWebFiltersOrder.HTTP_BASIC);

        return http.build();
    }
}
