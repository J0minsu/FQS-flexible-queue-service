package com.f4.fqs.commons.kafka;

/** Kafka 토픽과 컨슈머 그룹 이름. 결정 로그: 토픽은 용도별 소수만 둬요. */
public final class KafkaTopics {

    private KafkaTopics() {}

    /** 모든 큐 이벤트가 모이는 토픽. 키는 {@code {tenantId}:{queueId}}. */
    public static final String QUEUE_EVENTS = "fqs.queue-events";

    /** event_store 의 컨슈머 그룹 이름. */
    public static final String EVENT_STORE_GROUP = "fqs-event-store";
}
