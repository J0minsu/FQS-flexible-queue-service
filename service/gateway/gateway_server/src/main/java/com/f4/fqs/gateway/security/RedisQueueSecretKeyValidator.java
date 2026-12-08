package com.f4.fqs.gateway.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * queue_manage 서비스가 큐 생성 시 Redis 에 기록하는 매핑을 조회한다.
 * <pre>
 *   key   : {secretKey}           (Set)
 *   member: {queueName}
 * </pre>
 * 예전 버전의 queue_manage 는 member 를 JSON 문자열(따옴표 포함, 예: "\"my-queue\"")로 저장했기 때문에
 * 이미 만들어진 큐도 계속 동작하도록 두 형태를 모두 허용한다.
 * Redis 오류나 타입 불일치(WRONGTYPE)는 모두 "권한 없음"으로 처리한다(fail-closed).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisQueueSecretKeyValidator implements QueueSecretKeyValidator {

    private final ReactiveStringRedisTemplate redisTemplate;

    @Override
    public Mono<Boolean> isAuthorized(String secretKey, String queueName) {
        if (secretKey == null || secretKey.isBlank() || queueName == null || queueName.isBlank()) {
            return Mono.just(false);
        }

        return redisTemplate.opsForSet().isMember(secretKey, queueName)
                .flatMap(found -> found
                        ? Mono.just(true)
                        : redisTemplate.opsForSet().isMember(secretKey, legacyJsonMember(queueName)))
                .defaultIfEmpty(false)
                .onErrorResume(e -> {
                    log.warn("Failed to validate secret key for queue [{}]: {}", queueName, e.getMessage());
                    return Mono.just(false);
                });
    }

    private static String legacyJsonMember(String queueName) {
        return "\"" + queueName.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
