package com.f4.fqs.commons.kafka_common.util;

public final class CommonConstraints {

    public static final String KAFKA_TOPIC_EVENT_PREFIX = "EVENT_";
    public static final String KAFKA_TOPIC_QUEUE_PREFIX = "QUEUE_";
    public static final String QUEUE_NAME = "queue";

    /** 모든 큐 이벤트가 모이는 토픽. 키는 {@code {tenantId}:{queueId}} (결정 로그). */
    public static final String QUEUE_EVENTS_TOPIC = "fqs.queue-events";

    /** event_store 의 컨슈머 그룹 이름. */
    public static final String EVENT_STORE_GROUP = "fqs-event-store";

}
