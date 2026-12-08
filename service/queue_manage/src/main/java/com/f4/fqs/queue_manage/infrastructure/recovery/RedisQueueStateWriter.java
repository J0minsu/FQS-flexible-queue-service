package com.f4.fqs.queue_manage.infrastructure.recovery;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.f4.fqs.commons.domain.queue.QueueRedisKeys.*;

/**
 * 다시 만든 큐 상태를 Redis 에 써요. 이미 있는 값은 망가뜨리지 않게 써요 (Redis 가 일부만 남아 있어도 안전).
 * <ul>
 *   <li>대기열: {@code ZADD NX} 로 없는 사람만 넣어요.</li>
 *   <li>입장 기록: 아직 만료 전인 것만 넣고, 입장 처리된 적 있는 사람은 대기열에서 지워요.</li>
 *   <li>seq: 지금 값보다 클 때만 올려요. 새로 발급되는 번호가 복구된 사람보다 앞서지 않게요.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class RedisQueueStateWriter {

    private static final int BATCH = 1_000;

    /** seq 를 "더 클 때만" 올리는 스크립트. GET 과 SET 을 따로 하면 그 사이에 INCR 이 끼어들 수 있어요. */
    private static final DefaultRedisScript<Long> SET_SEQ_IF_GREATER = new DefaultRedisScript<>(
            "local cur = tonumber(redis.call('GET', KEYS[1]) or '0') "
                    + "local v = tonumber(ARGV[1]) "
                    + "if v > cur then redis.call('SET', KEYS[1], v) return v end "
                    + "return cur", Long.class);

    private final StringRedisTemplate redis;

    public void write(QueueStateRebuilder.QueueState state) {
        long id = state.queueId;
        writeZset(waiting(id), state.waiting, true);
        writeZset(admitted(id), state.admitted, false);
        if (!state.consumed.isEmpty()) {
            List<String> consumed = state.consumed.stream().map(UUID::toString).toList();
            for (int i = 0; i < consumed.size(); i += BATCH) {
                redis.opsForZSet().remove(waiting(id), consumed.subList(i, Math.min(i + BATCH, consumed.size())).toArray());
            }
        }
        if (state.maxSeq > 0) {
            redis.execute(SET_SEQ_IF_GREATER, List.of(seq(id)), String.valueOf(state.maxSeq));
        }
    }

    private void writeZset(String key, Map<UUID, Long> members, boolean onlyIfAbsent) {
        List<Map.Entry<UUID, Long>> entries = new ArrayList<>(members.entrySet());
        for (int i = 0; i < entries.size(); i += BATCH) {
            Set<ZSetOperations.TypedTuple<String>> tuples = new HashSet<>();
            for (Map.Entry<UUID, Long> e : entries.subList(i, Math.min(i + BATCH, entries.size()))) {
                tuples.add(new DefaultTypedTuple<>(e.getKey().toString(), e.getValue().doubleValue()));
            }
            if (onlyIfAbsent) {
                redis.opsForZSet().addIfAbsent(key, tuples);
            } else {
                redis.opsForZSet().add(key, tuples);
            }
        }
    }
}
