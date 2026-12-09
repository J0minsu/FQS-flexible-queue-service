package com.f4.fqs.commons.kafka_common.message;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * 큐에서 일어난 일 하나. 토픽 {@code fqs.queue-events} 에 키 {@code {tenantId}:{queueId}} 로 발행해요.
 * <p>
 * 같은 큐의 이벤트는 같은 키라서 같은 파티션에 순서대로 쌓여요. Redis 를 잃었을 때 이 순서대로 다시 읽어서
 * 대기열을 복구해요 (결정 로그: "Redis 복구는 Kafka 이벤트 재생이 주 경로").
 *
 * @param schemaVersion 스키마 버전. 필드를 바꾸면 올려요. 소비자는 모르는 필드를 무시해요.
 * @param eventId       이벤트마다 새 UUID. 재전송으로 같은 이벤트가 두 번 와도 소비자가 걸러낼 수 있어요.
 * @param tenantId      큐 주인. 게이트웨이를 거치지 않은 호출(테스트 등)에서는 비어 있을 수 있어요.
 * @param queueId       큐 ID.
 * @param eventType     무슨 일인지.
 * @param userId        대기자 ID. 큐 단위 이벤트(START/END)에서는 비어 있어요.
 * @param seq           ADD_QUEUE 에만 있어요. Redis 의 {@code queue:{id}:seq} 가 준 번호라서 복구할 때 이 값을 점수로 넣으면 원래 순서가 그대로 돌아와요.
 * @param occurredAt    UTC 시각.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NONE)
public record QueueEvent(
        int schemaVersion,
        UUID eventId,
        Long tenantId,
        long queueId,
        EventType eventType,
        UUID userId,
        Long seq,
        Instant occurredAt
) implements Serializable {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public static QueueEvent startQueue(Long tenantId, long queueId) {
        return of(tenantId, queueId, EventType.START_QUEUE, null, null);
    }

    public static QueueEvent addQueue(Long tenantId, long queueId, UUID userId, long seq) {
        return of(tenantId, queueId, EventType.ADD_QUEUE, userId, seq);
    }

    public static QueueEvent consumeQueue(Long tenantId, long queueId, UUID userId) {
        return of(tenantId, queueId, EventType.CONSUME_QUEUE, userId, null);
    }

    /**
     * 아웃박스에서 꺼낸 입장 이벤트. eventId 와 시각을 호출자가 정해요.
     * 같은 아웃박스 항목을 여러 번 보내도 eventId 가 같아서, 소비자(복구 재생 등)가 한 번만 반영해요.
     */
    public static QueueEvent consumeQueue(Long tenantId, long queueId, UUID userId, UUID eventId, Instant occurredAt) {
        return new QueueEvent(CURRENT_SCHEMA_VERSION, eventId, tenantId, queueId, EventType.CONSUME_QUEUE, userId, null, occurredAt);
    }

    public static QueueEvent endQueue(Long tenantId, long queueId) {
        return of(tenantId, queueId, EventType.END_QUEUE, null, null);
    }

    private static QueueEvent of(Long tenantId, long queueId, EventType type, UUID userId, Long seq) {
        return new QueueEvent(CURRENT_SCHEMA_VERSION, UUID.randomUUID(), tenantId, queueId, type, userId, seq, Instant.now());
    }

    /** 파티션 키. 같은 큐는 항상 같은 파티션으로 가서 순서가 지켜져요. */
    @JsonIgnore
    public String partitionKey() {
        return partitionKey(tenantId, queueId);
    }

    public static String partitionKey(Long tenantId, long queueId) {
        return (tenantId == null ? "unknown" : tenantId.toString()) + ":" + queueId;
    }
}
