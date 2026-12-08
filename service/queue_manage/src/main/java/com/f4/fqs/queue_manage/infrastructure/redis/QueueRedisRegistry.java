package com.f4.fqs.queue_manage.infrastructure.redis;

import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.domain.model.Queue;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.f4.fqs.commons.domain.queue.QueueRedisKeys.*;

/**
 * 큐 서버와 게이트웨이가 읽는 Redis 값을 쓰는 곳. 키 규칙은 {@link com.f4.fqs.commons.domain.queue.QueueRedisKeys}.
 * <ul>
 *   <li>{@code queue:{id}:meta} 는 큐 서버의 Lua 스크립트가 상태와 상한을 확인할 때 읽어요.</li>
 *   <li>{@code secret:{hash}} 는 게이트웨이가 인증과 라우팅을 한 번에 할 때 읽어요.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class QueueRedisRegistry {

    private final StringRedisTemplate redis;

    /** 끝난 큐의 대기열 키를 남겨 둘 시간. 그동안은 순번 조회가 "이미 입장함" 같은 응답을 계속 줄 수 있어요. */
    @Value("${fqs.queue.ended-retention:1h}")
    private Duration endedRetention = Duration.ofHours(1);

    public void register(Queue queue) {
        long id = queue.getId();
        redis.opsForHash().putAll(meta(id), Map.of(
                FIELD_STATUS, queue.getStatus().name(),
                FIELD_MAX_WAITING, String.valueOf(queue.getMaxWaiting()),
                FIELD_TENANT_ID, String.valueOf(queue.getTenantId())));
        redis.opsForHash().putAll(secretByHash(queue.getSecretKeyHash()), Map.of(
                FIELD_QUEUE_ID, String.valueOf(id),
                FIELD_TENANT_ID, String.valueOf(queue.getTenantId()),
                FIELD_TIER, queue.getTier().name(),
                FIELD_STATUS, queue.getStatus().name(),
                // 공유 티어는 게이트웨이의 기본 라우트(lb://queue-service)로 가요. 전용 티어만 주소를 채워요.
                FIELD_ENDPOINT, ""));
    }

    public void updateStatus(Queue queue) {
        QueueStatus status = queue.getStatus();
        long id = queue.getId();
        redis.opsForHash().put(meta(id), FIELD_STATUS, status.name());

        if (status.isTerminal()) {
            // 끝난 큐의 secretKey 는 바로 통과하지 못하게 지우고, 대기열 키는 잠깐 두었다가 사라지게 해요.
            redis.delete(secretByHash(queue.getSecretKeyHash()));
            for (String key : List.of(meta(id), waiting(id), seq(id), admitted(id))) {
                redis.expire(key, endedRetention);
            }
        } else {
            redis.opsForHash().put(secretByHash(queue.getSecretKeyHash()), FIELD_STATUS, status.name());
        }
    }

    private static String secretByHash(String secretKeyHash) {
        return "secret:" + secretKeyHash;
    }
}
