package com.f4.fqs.queue_manage.infrastructure.recovery;

import com.f4.fqs.commons.kafka_common.message.QueueEvent;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Kafka 의 큐 이벤트를 순서대로 접어서(fold) 큐별 Redis 상태를 다시 만들어요. 순수 로직이라 Kafka 와 Redis 없이 테스트해요.
 * <ul>
 *   <li>ADD_QUEUE(seq) → 대기열에 넣어요. 점수는 원래 seq 라서 순서가 그대로 돌아와요.</li>
 *   <li>CONSUME_QUEUE → 대기열에서 빼고, 입장 기록(만료 = 이벤트 시각 + admittedTtl)에 넣어요. 이미 만료됐으면 버려요.</li>
 *   <li>END_QUEUE → 그 큐는 통째로 버려요.</li>
 *   <li>같은 eventId 는 한 번만 반영해요 (프로듀서 재전송 대비).</li>
 *   <li>seq 가 없는 ADD(스키마 이전 이벤트)는 순서를 알 수 없어서 건너뛰고 개수만 세요.</li>
 * </ul>
 * 대상 큐(DB 에서 아직 끝나지 않은 큐)만 모아요. 나머지 이벤트는 읽고 버려요.
 */
public class QueueStateRebuilder {

    private final Set<Long> targetQueueIds;
    private final Duration admittedTtl;
    private final Instant now;
    private final Map<Long, QueueState> states = new HashMap<>();
    private final Set<UUID> seenEventIds = new HashSet<>();
    private long eventsRead;
    private long duplicatesSkipped;
    private long addsWithoutSeq;

    public QueueStateRebuilder(Collection<Long> targetQueueIds, Duration admittedTtl, Instant now) {
        this.targetQueueIds = Set.copyOf(targetQueueIds);
        this.admittedTtl = admittedTtl;
        this.now = now;
    }

    public void apply(QueueEvent event) {
        eventsRead++;
        if (event == null || !targetQueueIds.contains(event.queueId())) {
            return;
        }
        if (event.eventId() != null && !seenEventIds.add(event.eventId())) {
            duplicatesSkipped++;
            return;
        }
        QueueState state = states.computeIfAbsent(event.queueId(), QueueState::new);
        switch (event.eventType()) {
            case ADD_QUEUE -> {
                if (event.seq() == null || event.userId() == null) {
                    addsWithoutSeq++;
                    return;
                }
                if (!state.consumed.contains(event.userId())) {
                    state.waiting.put(event.userId(), event.seq());
                }
                state.maxSeq = Math.max(state.maxSeq, event.seq());
            }
            case CONSUME_QUEUE -> {
                if (event.userId() == null) return;
                state.waiting.remove(event.userId());
                state.consumed.add(event.userId());
                Instant expireAt = event.occurredAt() == null ? now.plus(admittedTtl) : event.occurredAt().plus(admittedTtl);
                if (expireAt.isAfter(now)) {
                    state.admitted.put(event.userId(), expireAt.toEpochMilli());
                } else {
                    state.admitted.remove(event.userId());
                }
            }
            case END_QUEUE -> state.ended = true;
            default -> {
            }
        }
    }

    /** 다시 만들 큐 상태들. 끝난 큐는 빠져요. */
    public List<QueueState> result() {
        return states.values().stream().filter(s -> !s.ended).toList();
    }

    public long eventsRead() {
        return eventsRead;
    }

    public long duplicatesSkipped() {
        return duplicatesSkipped;
    }

    public long addsWithoutSeq() {
        return addsWithoutSeq;
    }

    /** 큐 하나의 복구 상태. waiting 은 userId → seq, admitted 는 userId → 만료 시각(ms). */
    public static final class QueueState {
        public final long queueId;
        public final Map<UUID, Long> waiting = new LinkedHashMap<>();
        public final Map<UUID, Long> admitted = new LinkedHashMap<>();
        /** 입장 처리된 적 있는 사람 전부 (입장 기록이 만료됐어도). 남아 있는 Redis 대기열에서 지울 때 써요. */
        public final Set<UUID> consumed = new LinkedHashSet<>();
        public long maxSeq;
        boolean ended;

        QueueState(long queueId) {
            this.queueId = queueId;
        }
    }
}
