package com.f4.fqs.auth.client;

import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;

/** UserServiceClient 전용 설정. @Configuration 을 붙이지 않아서 다른 Feign 클라이언트에는 적용되지 않아요. */
public class UserServiceClientConfig {

    @Bean
    public ErrorDecoder userServiceErrorDecoder() {
        return new UserServiceErrorDecoder();
    }
}
