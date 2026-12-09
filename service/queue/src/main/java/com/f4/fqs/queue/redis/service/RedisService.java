package com.f4.fqs.queue.redis.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.f4.fqs.commons.domain.queue.QueueRedisKeys.*;

/**
 * 한 서버가 여러 큐를 처리하는 대기열 저장소. 큐마다 {@code queue:{queueId}:*} 키를 써요.
 * <p>
 * 진입, 입장, 순번 조회는 각각 Lua 스크립트 하나로 처리해서 Redis 안에서 원자적으로 끝나요.
 * 큐 서버가 여러 대여도 같은 사용자가 두 번 입장하거나 상한을 넘어 들어가는 일이 없어요.
 */
@Service
public class RedisService {

    private static final RedisScript<Long> ENQUEUE = RedisScript.of(new ClassPathResource("scripts/enqueue.lua"), Long.class);
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final RedisScript<List<String>> CONSUME = (RedisScript) RedisScript.of(new ClassPathResource("scripts/consume.lua"), List.class);
    private static final RedisScript<Long> RANK = RedisScript.of(new ClassPathResource("scripts/rank.lua"), Long.class);

    private final ReactiveRedisTemplate<String, String> redis;
    private final Duration admittedTtl;

    public RedisService(ReactiveRedisTemplate<String, String> redis,
                        @Value("${fqs.queue.admitted-ttl:10m}") Duration admittedTtl) {
        this.redis = redis;
        this.admittedTtl = admittedTtl;
    }

    /** @return 발급된 진입 순번 (1부터) */
    public Mono<Long> lineUp(long queueId, UUID userId) {
        return redis.execute(ENQUEUE, List.of(meta(queueId), waiting(queueId), seq(queueId)), List.of(userId.toString()))
                .next()
                .flatMap(result -> {
                    if (result > 0) return Mono.just(result);
                    if (result == -1) return Mono.error(new BusinessException(QueueErrorCode.QUEUE_NOT_FOUND));
                    if (result == -2) return Mono.error(new BusinessException(QueueErrorCode.QUEUE_NOT_ACCEPTING));
                    return Mono.error(new BusinessException(QueueErrorCode.QUEUE_FULL));
                });
    }

    /**
     * 대기열 앞에서부터 최대 size 명을 꺼내고 입장 완료로 기록해요.
     * ZPOPMIN 과 기록을 한 스크립트에서 해서, 여러 요청이 동시에 와도 같은 사용자가 두 번 나오지 않아요.
     * 같은 스크립트에서 입장 이벤트를 아웃박스({@code queue:{id}:outbox})에도 남겨요. Kafka 발행은 그 뒤에 따로 해요.
     */
    public Mono<List<String>> consume(Long tenantId, long queueId, int size) {
        return redis.execute(CONSUME, List.of(meta(queueId), waiting(queueId), admitted(queueId), outbox(queueId)),
                        List.of(String.valueOf(size), String.valueOf(admittedTtl.toMillis()), tenantId == null ? "" : tenantId.toString()))
                .next()
                .flatMap(result -> switch (result.get(0)) {
                    case "OK" -> Mono.just(List.copyOf(result.subList(1, result.size())));
                    case "NOT_FOUND" -> Mono.error(new BusinessException(QueueErrorCode.QUEUE_NOT_FOUND));
                    default -> Mono.error(new BusinessException(QueueErrorCode.QUEUE_NOT_CONSUMABLE));
                });
    }

    /** @return 0 부터 시작하는 순번 */
    public Mono<Long> getMyRank(long queueId, String userId) {
        return redis.execute(RANK, List.of(meta(queueId), waiting(queueId), admitted(queueId)), List.of(userId))
                .next()
                .flatMap(result -> {
                    if (result >= 0) return Mono.just(result);
                    if (result == -2) return Mono.error(new BusinessException(QueueErrorCode.ALREADY_ADMITTED));
                    if (result == -3) return Mono.error(new BusinessException(QueueErrorCode.QUEUE_NOT_FOUND));
                    return Mono.error(new BusinessException(QueueErrorCode.NOT_EXIST_WAITING_INFO));
                });
    }
}
