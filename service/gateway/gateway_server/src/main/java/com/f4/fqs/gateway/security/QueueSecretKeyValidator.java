package com.f4.fqs.gateway.security;

import reactor.core.publisher.Mono;

/**
 * 고객이 SDK 로 보낸 secretKey 가 요청 경로의 큐(queueName)에 대한 권한이 있는지 검사한다.
 */
public interface QueueSecretKeyValidator {

    Mono<Boolean> isAuthorized(String secretKey, String queueName);
}
