package com.f4.fqs.gateway.security;

import reactor.core.publisher.Mono;

/**
 * 고객이 SDK 로 보낸 secretKey 가 경로의 queueId 에 발급된 키인지 확인해요.
 * 맞으면 큐 정보를, 아니면 빈 Mono 를 돌려줘요.
 */
public interface QueueAccessResolver {

    Mono<QueueAccess> resolve(String secretKey, long queueId);
}
