package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.kafka.producer.EventSourcingExecutor;
import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 큐 단위 이벤트(시작/종료)를 발행해요. 결과를 기다리지 않고, 실패는 로그와 지표로만 남아요. */
@Service
@RequiredArgsConstructor
public class KafkaService {

    private final EventSourcingExecutor executor;

    public void startQueueCommand(Long tenantId, long queueId) {
        executor.createEvent(QueueEvent.startQueue(tenantId, queueId));
    }

    public void endQueueCommand(Long tenantId, long queueId) {
        executor.createEvent(QueueEvent.endQueue(tenantId, queueId));
    }
}
