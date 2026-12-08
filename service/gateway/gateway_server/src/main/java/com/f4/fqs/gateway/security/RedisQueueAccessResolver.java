package com.f4.fqs.gateway.security;

import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueTier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.Map;

import static com.f4.fqs.commons.domain.queue.QueueRedisKeys.*;

/**
 * queue_manage 가 큐를 만들 때 쓰는 {@code secret:{sha256(secretKey)}} 해시를 읽어요.
 * secretKey 원문은 Redis 에도 없어서, Redis 가 새어도 키를 그대로 쓸 수는 없어요.
 * Redis 오류, 값 누락, 형식 오류는 모두 "권한 없음"으로 처리해요 (fail-closed).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisQueueAccessResolver implements QueueAccessResolver {

    private final ReactiveStringRedisTemplate redisTemplate;

    @Override
    public Mono<QueueAccess> resolve(String secretKey, long queueId) {
        if (secretKey == null || secretKey.isBlank()) {
            return Mono.empty();
        }

        return redisTemplate.<String, String>opsForHash().entries(QueueRedisKeys.secret(secretKey))
                .collectMap(Map.Entry::getKey, Map.Entry::getValue)
                .flatMap(fields -> Mono.justOrEmpty(toAccess(fields, queueId)))
                .onErrorResume(e -> {
                    log.warn("Failed to resolve secret key for queue [{}]: {}", queueId, e.getMessage());
                    return Mono.empty();
                });
    }

    private static QueueAccess toAccess(Map<String, String> fields, long queueId) {
        if (!String.valueOf(queueId).equals(fields.get(FIELD_QUEUE_ID))) {
            return null;
        }
        try {
            QueueTier tier = QueueTier.valueOf(fields.getOrDefault(FIELD_TIER, QueueTier.SHARED.name()));
            return new QueueAccess(queueId, fields.get(FIELD_TENANT_ID), tier, fields.get(FIELD_ENDPOINT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
