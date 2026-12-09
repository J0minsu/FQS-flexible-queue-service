package com.f4.fqs.gateway.config;

import com.f4.fqs.gateway.security.GatewayAuthenticationFilter;
import com.f4.fqs.gateway.security.QueueAccessResolver;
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
            "/actuator/health"
    );

    @Bean
    public SecurityWebFilterChain securityFilterChain(ServerHttpSecurity http,
                                                      @Value("${service.jwt.secret-key}") String jwtSecretKey,
                                                      QueueAccessResolver queueAccessResolver,
                                                      // 관리 포트를 따로 열면(부하 테스트 compose) Prometheus 가 인증 없이 지표를 읽어요
                                                      @Value("${management.server.port:-1}") int managementPort) {
        http
                .csrf(ServerHttpSecurity.CsrfSpec::disable) // csrf 비활성화
                .addFilterAt(
                        new GatewayAuthenticationFilter(WHITE_LIST, jwtSecretKey, queueAccessResolver, managementPort),
                        SecurityWebFiltersOrder.HTTP_BASIC);

        return http.build();
    }
}
